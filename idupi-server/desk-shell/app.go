//go:build windows

package main

import (
	"context"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sync"
	"sync/atomic"
	"time"
)

const (
	bubbleLogicalSize = 120
	panelLogicalW     = 460
	panelLogicalH     = 720
)

// app owns every piece of live state: the two windows, the tray icon, the badge
// counters and the server watchers. All fields that the WndProc reads are
// guarded (uiMu) or atomic; drawing always happens on the window's own thread.
type app struct {
	cfg      Config
	log      *logger
	readFile func(string) ([]byte, error)

	statePath string
	stateMu   sync.Mutex
	state     deskState

	bubbleHWND uintptr
	bubbleSize int32
	dpi        uint32

	panel *panel
	tray  trayIcon

	uiMu        sync.Mutex
	unread      int
	controlling bool
	status      serverState
	hover       bool
	flash       bubbleFlash
	flashGen    int
	flashEnd    time.Time

	ctx     context.Context
	cancel  context.CancelFunc
	retryCh chan struct{}

	quitting     atomic.Bool
	hotkeyWindow uintptr
	singleMutex  uintptr
	showEvent    uintptr
}

func newApp(cfg Config, log *logger) *app {
	ctx, cancel := context.WithCancel(context.Background())
	a := &app{
		cfg:       cfg,
		log:       log,
		readFile:  os.ReadFile,
		ctx:       ctx,
		cancel:    cancel,
		retryCh:   make(chan struct{}, 1),
		statePath: filepath.Join(cfg.DataDir, "desk-shell.json"),
	}
	a.state = a.loadOrInitState()
	return a
}

// token re-reads the token file on every use so a server restart that rotates
// the token does not leave the shell stuck.
func (a *app) token() string { return a.cfg.resolveToken(a.readFile) }

func (a *app) logf(format string, args ...any) {
	if a.log != nil {
		a.log.printf(format, args...)
	}
}

func (a *app) webviewDataDir() string {
	dir := filepath.Join(a.cfg.DataDir, "webview")
	_ = os.MkdirAll(dir, 0o755)
	return dir
}

// --- persisted window state -------------------------------------------------

func (a *app) loadOrInitState() deskState {
	a.dpi = systemDPI()
	a.bubbleSize = scaleFor(a.dpi, bubbleLogicalSize)
	work := primaryWorkArea()
	panelW := scaleFor(a.dpi, panelLogicalW)
	panelH := scaleFor(a.dpi, panelLogicalH)

	loaded, err := loadState(a.statePath)
	if err != nil {
		a.logf("estado: no se pudo leer (%v); uso los valores por defecto", errKind(err))
		loaded = deskState{}
	}
	s := normalizeState(loaded, work, a.bubbleSize, panelW, panelH)
	s.Bubble = clampRect(s.Bubble, work)
	s.Panel = clampRect(s.Panel, work)
	return s
}

func (a *app) stateSnapshot() deskState {
	a.stateMu.Lock()
	defer a.stateMu.Unlock()
	return a.state
}

func (a *app) saveState() {
	a.stateMu.Lock()
	s := a.state
	a.stateMu.Unlock()
	if err := saveState(a.statePath, s); err != nil {
		a.logf("estado: no se pudo guardar (%v)", errKind(err))
	}
}

// persistBubbleRect stores the bubble's current screen position. It is called
// after a drag and never during it.
func (a *app) persistBubbleRect() {
	if a.bubbleHWND == 0 {
		return
	}
	r := windowRectOf(a.bubbleHWND)
	if !r.valid() {
		return
	}
	a.stateMu.Lock()
	a.state.Bubble = r
	a.stateMu.Unlock()
	a.saveState()
}

func (a *app) persistPanelRect(hwnd uintptr) {
	if hwnd == 0 || !isWindowVisible(hwnd) {
		return
	}
	r := windowRectOf(hwnd)
	if !r.valid() || r.W < 200 || r.H < 200 {
		return
	}
	a.stateMu.Lock()
	a.state.Panel = r
	a.stateMu.Unlock()
	a.saveState()
}

// reflowAfterDisplayChange clamps both windows into the new work areas after a
// monitor is plugged, unplugged or rescaled.
func (a *app) reflowAfterDisplayChange() {
	if a.bubbleHWND == 0 {
		return
	}
	a.dpi = getDpiForWindow(a.bubbleHWND)
	a.bubbleSize = scaleFor(a.dpi, bubbleLogicalSize)
	r := windowRectOf(a.bubbleHWND)
	work := workAreaFor(point32{X: r.X + r.W/2, Y: r.Y + r.H/2})
	r = clampRect(r, work)
	setWindowPos(a.bubbleHWND, hWndTopMost, r, swpNoActivate)
	a.stateMu.Lock()
	a.state.Bubble = r
	a.stateMu.Unlock()
	a.requestRedraw()
	if a.panel != nil {
		a.panel.reflow()
	}
}

// --- badge / status state ---------------------------------------------------

func (a *app) getStatus() serverState {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	return a.status
}

func (a *app) setStatus(s serverState) {
	a.uiMu.Lock()
	prev := a.status
	a.status = s
	a.uiMu.Unlock()
	if prev == s {
		return
	}
	switch s {
	case serverOnline:
		a.logf("servidor: en línea")
	case serverOffline:
		a.logf("servidor: no disponible")
	case serverUnauthorized:
		a.logf("servidor: token no aceptado")
	}
	a.requestRedraw()
	a.updateTrayTip()
	if a.panel != nil {
		a.panel.onServerStatus(prev, s)
	}
}

func (a *app) setUnread(n int) {
	if n < 0 {
		n = 0
	}
	a.uiMu.Lock()
	changed := a.unread != n
	a.unread = n
	a.uiMu.Unlock()
	if changed {
		a.requestRedraw()
		a.updateTrayTip()
	}
}

// setControlling mirrors the server's `computer` event on the bubble and the
// tray tooltip. It never decides policy; the server does.
func (a *app) setControlling(v bool) {
	a.uiMu.Lock()
	changed := a.controlling != v
	a.controlling = v
	a.uiMu.Unlock()
	if changed {
		a.requestRedraw()
		a.updateTrayTip()
	}
}

func (a *app) isControlling() bool {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	return a.controlling
}

func (a *app) bumpUnread() {
	a.uiMu.Lock()
	a.unread++
	n := a.unread
	a.uiMu.Unlock()
	a.logf("notificación: sin leer %d", n)
	a.requestRedraw()
	a.updateTrayTip()
}

func (a *app) setHover(v bool) {
	a.uiMu.Lock()
	changed := a.hover != v
	a.hover = v
	a.uiMu.Unlock()
	if changed {
		a.requestRedraw()
	}
}

func (a *app) startFlash(f bubbleFlash, d time.Duration) {
	a.uiMu.Lock()
	a.flash = f
	a.flashGen++
	gen := a.flashGen
	if d > 0 {
		a.flashEnd = time.Now().Add(d)
	} else {
		a.flashEnd = time.Time{}
	}
	a.uiMu.Unlock()
	a.requestRedraw()
	if d > 0 {
		go func() {
			select {
			case <-a.ctx.Done():
			case <-time.After(d):
				a.clearFlash(gen)
			}
		}()
	}
}

func (a *app) clearFlash(gen int) {
	a.uiMu.Lock()
	if a.flashGen != gen {
		a.uiMu.Unlock()
		return
	}
	a.flash = flashNone
	a.flashEnd = time.Time{}
	a.uiMu.Unlock()
	a.requestRedraw()
}

func (a *app) currentBubbleOptions() bubbleOptions {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	flash := a.flash
	if !a.flashEnd.IsZero() && time.Now().After(a.flashEnd) {
		flash = flashNone
	}
	return bubbleOptions{
		Hover:       a.hover,
		Unread:      a.unread,
		Status:      a.status,
		Flash:       flash,
		Shadow:      true,
		Controlling: a.controlling,
	}
}

func (a *app) requestRedraw() {
	if a.bubbleHWND != 0 {
		procPostMessageW.Call(a.bubbleHWND, msgRedraw, 0, 0)
	}
}

// drawBubble must run on the thread that created the bubble window.
func (a *app) drawBubble() {
	if a.bubbleHWND == 0 {
		return
	}
	size := int(a.bubbleSize)
	if size < 8 {
		return
	}
	bgra := renderBubble(size, a.currentBubbleOptions())
	a.uploadBubble(bgra)
}

// --- panel actions ----------------------------------------------------------

func (a *app) togglePanel() {
	if a.panel == nil {
		return
	}
	if !a.panel.active() {
		// Not ready yet (or failed): showPanel waits for readiness and reports
		// a real failure with the install hint.
		a.showPanel()
		return
	}
	if a.panel.visibleNow() {
		a.hidePanel()
		return
	}
	a.showPanel()
}

func (a *app) showPanel() {
	if a.panel == nil {
		return
	}
	if !a.panel.active() {
		if reason := a.panel.failureReason(); reason != "" {
			a.explainMissingPanel()
			return
		}
		// The WebView2 window takes a moment to come up at startup. One pending
		// open is enough: wait for readiness instead of showing a box.
		go func() {
			select {
			case <-a.panel.ready:
				a.showPanel()
			case <-a.ctx.Done():
			case <-time.After(10 * time.Second):
				a.logf("panel: no quedó listo a tiempo")
			}
		}()
		return
	}
	a.panel.show()
	a.setUnread(0)
	a.updateTrayTip()
}

func (a *app) hidePanel() {
	if a.panel == nil {
		return
	}
	a.panel.hide()
	a.updateTrayTip()
}

func (a *app) explainMissingPanel() {
	if a.panel != nil && a.panel.failureReason() != "" {
		messageBox("El panel necesita Microsoft Edge WebView2.\n\n"+a.panel.failureReason()+
			"\n\nInstálalo desde https://developer.microsoft.com/microsoft-edge/webview2/ y vuelve a abrir IDUPI Desk.",
			"IDUPI Desk", mbOK|mbIconError)
		return
	}
	messageBox("El panel todavía se está preparando. Espera un momento y vuelve a intentar.",
		"IDUPI Desk", mbOK|mbIconInfo)
}

// --- server watchers --------------------------------------------------------

func (a *app) wakeProbe() {
	select {
	case a.retryCh <- struct{}{}:
	default:
	}
}

func (a *app) runProbe() {
	probe := func() {
		reachable := serverReachable(a.ctx, hostPort(a.cfg.BaseURL), 900*time.Millisecond)
		if !reachable {
			a.setStatus(serverOffline)
			return
		}
		// A reachable port does not prove the token is accepted; keep the
		// unauthorized ink until the stream connects.
		if a.getStatus() != serverUnauthorized {
			a.setStatus(serverOnline)
		}
	}
	probe()
	for {
		interval := 4 * time.Second
		if a.getStatus() == serverOnline {
			interval = 20 * time.Second
		}
		select {
		case <-a.ctx.Done():
			return
		case <-a.retryCh:
			probe()
		case <-time.After(interval):
			probe()
		}
	}
}

func (a *app) runSSE() {
	client := &sseClient{baseURL: a.cfg.BaseURL, token: a.token}
	attempt := 0
	for {
		if a.ctx.Err() != nil {
			return
		}
		err := client.stream(a.ctx, func(f sseFrame) {
			if active, ok := classifyComputer(f); ok {
				a.setControlling(active)
			}
			hint := classifyNotification(f)
			if !hint.IsNotification {
				return
			}
			// While the panel is open the desk feed is on screen; nothing is
			// "unread" behind a visible feed.
			if a.panel != nil && a.panel.visibleNow() {
				return
			}
			if hint.HasUnread {
				a.setUnread(hint.Unread)
			} else {
				a.bumpUnread()
			}
		}, func(st sseConnState) {
			switch st {
			case sseConnected:
				attempt = 0
				a.setStatus(serverOnline)
			case sseUnauthorized:
				a.setStatus(serverUnauthorized)
			case sseDisconnected:
				a.wakeProbe()
			}
		})
		if a.ctx.Err() != nil {
			return
		}
		if err != nil && !errors.Is(err, errSSEUnauthorized) {
			// A dead endpoint would otherwise log every retry; keep the first
			// failure of a streak and a periodic reminder.
			if attempt == 0 || attempt%10 == 0 {
				a.logf("stream: se cortó (%v)", errKind(err))
			}
		}
		attempt++
		select {
		case <-a.ctx.Done():
			return
		case <-time.After(streamRetryDelay(attempt)):
		}
	}
}

// --- file drops -------------------------------------------------------------

func (a *app) handleDroppedFiles(hdrop uintptr) {
	defer procDragFinish.Call(hdrop)
	count, _, _ := procDragQueryFileW.Call(hdrop, 0xFFFFFFFF, 0, 0)
	paths := make([]string, 0, int(count))
	for i := 0; i < int(count); i++ {
		buf := make([]uint16, 4096)
		n, _, _ := procDragQueryFileW.Call(hdrop, uintptr(i), uintptr(unsafePointer(&buf[0])), uintptr(len(buf)))
		if n > 0 && int(n) < len(buf) {
			paths = append(paths, syscallUTF16ToString(buf[:n]))
		}
	}
	if len(paths) == 0 {
		return
	}
	a.logf("arrastre: %d archivo(s)", len(paths))
	go a.uploadDropped(paths)
}

func (a *app) uploadDropped(paths []string) {
	a.startFlash(flashUploading, 0)
	ctx, cancel := context.WithTimeout(a.ctx, 5*time.Minute)
	defer cancel()
	client := newAttachmentClient(a.cfg.BaseURL, a.token)
	res := client.uploadFiles(ctx, paths)
	a.logf("adjuntos: enviados=%d omitidos=%d fallidos=%d", res.Uploaded, res.Skipped, res.Failed)
	switch {
	case res.Failed > 0:
		a.startFlash(flashError, 2*time.Second)
	case res.Uploaded == 0:
		a.startFlash(flashNone, 0)
	default:
		a.startFlash(flashSuccess, 1500*time.Millisecond)
	}
	a.notifyUpload(res)
}

func (a *app) notifyUpload(res uploadResult) {
	parts := ""
	if res.Uploaded > 0 {
		parts = fmt.Sprintf("Archivos enviados: %d", res.Uploaded)
	}
	if res.Skipped > 0 {
		parts += fmt.Sprintf("\nOmitidos (carpetas o más de 50 MB): %d", res.Skipped)
	}
	if res.Failed > 0 {
		parts += fmt.Sprintf("\nNo se pudieron enviar: %d", res.Failed)
	}
	if parts == "" {
		return
	}
	flags := uint32(niifInfo)
	if res.Failed > 0 {
		flags = niifWarning
	}
	a.balloon("IDUPI Desk", parts, flags)
}
