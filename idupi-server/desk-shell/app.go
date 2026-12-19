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
	// The panel opens at the owner's compact size, matching the gentle-dot
	// reference. panelMaxLogicalW caps the normal (non-maximized) width so a
	// stale state or a resize accident cannot bring back the old
	// drawer-dock-sized window.
	panelLogicalW    = 420
	panelLogicalH    = 640
	panelMaxLogicalW = 2 * panelLogicalW

	// The panel opens beside the bubble, never over it. The margin is the
	// slack to the work-area edge; the gap is the breathing room between the
	// bubble and the panel, both logical px scaled by the monitor DPI.
	panelMarginLogical = 12
	panelGapLogical    = 8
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
	monitors  []deskMonitor

	// bubbleHWND and bubbleSize are read from the animator, the panel and the
	// dock callbacks as well as the window thread; a DPI/display change writes
	// them, so they are atomic rather than plain fields.
	bubbleHWND atomic.Uintptr
	bubbleSize atomic.Int32
	dpi        uint32

	// lastToggleMillis debounces togglePanel (see toggleDebounced): a second
	// toggle inside the window is logged as "animacion" and ignored.
	lastToggleMillis atomic.Int64

	// Agent pointer (see agent_pointer_windows.go): target set by the SSE
	// goroutine, drawn on the bubble window thread.
	agentPtrHWND     atomic.Uintptr
	agentPtrX        atomic.Int32
	agentPtrY        atomic.Int32
	agentPtrAtMillis atomic.Int64
	agentPtrShow     atomic.Bool
	agentPtrDC       uintptr
	agentPtrBmp      uintptr
	agentPtrVisible  bool
	agentPtrApplied  bool
	agentPtrLastX    int32
	agentPtrLastY    int32

	panel *panel
	tray  trayIcon
	// cell is the transient cell-division overlay; nil when it could not be
	// created, in which case open/close keep the instant path.
	cell *cellDivision

	uiMu        sync.Mutex
	unread      int
	notice      turnNotice
	noticeTimer *time.Timer
	controlling bool
	accent      rgba // shared theme accent, indigo until the server answers
	status      serverState
	hover       bool
	flash       bubbleFlash
	flashGen    int
	flashEnd    time.Time
	working     bool
	approvals   map[string]struct{}
	trust       bool

	// dock owns the idle clock and the edge slide; see dock_windows.go.
	dock dockRuntime

	// retract hides an open panel while the agent drives the PC and brings it
	// back when the session ends; see retract.go.
	retract *panelRetract

	// dictation is the one local recognizer child; see dictation_windows.go.
	dictationMu sync.Mutex
	dictation   *dictationProcess

	// captureOpen guards the one native capture overlay; see
	// capture_overlay_windows.go.
	captureMu   sync.Mutex
	captureOpen bool

	// sprite is the liquid animator; nil until the bubble window exists. It is
	// swapped atomically because the stream goroutine pokes it from a command
	// callback while the window thread uploads frames.
	sprite    atomic.Pointer[bubbleAnimator]
	uploadBuf []byte
	// ulwFailureLogged bounds the UpdateLayeredWindow failure log to a single
	// line. The window thread is the only reader and writer.
	ulwFailureLogged bool

	// placeMu serializes panel placement: the bubble window thread re-anchors
	// during drags and dock slides while the panel/instance threads may place it
	// on show, so the two SetWindowPos calls must not interleave.
	placeMu sync.Mutex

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
		accent:    colIndigo,
		ctx:       ctx,
		cancel:    cancel,
		retryCh:   make(chan struct{}, 1),
		statePath: filepath.Join(cfg.DataDir, "desk-shell.json"),
	}
	a.state = a.loadOrInitState()
	a.retract = &panelRetract{app: a}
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
	monitors := enumerateDeskMonitors()
	a.stateMu.Lock()
	a.monitors = monitors
	a.stateMu.Unlock()

	// Logical sizes travel into the loader; it scales them for the resolved
	// monitor so a bubble restored on a 144 DPI display keeps its real size.
	s, migrated, err := loadNormalizedStateForMonitors(
		a.statePath, monitors, bubbleLogicalSize, panelLogicalW, panelLogicalH, panelMaxLogicalW,
	)
	if err != nil {
		a.logf("estado: no se pudo leer (%v); uso los valores por defecto", errKind(err))
	}
	selected := resolveMonitorForState(s, monitors)
	a.dpi = selected.DPI
	a.bubbleSize.Store(scaleFor(a.dpi, bubbleLogicalSize))
	s.Monitor.Name = selected.Name
	s.Monitor.DPI = selected.DPI
	s.Bubble = clampRect(s.Bubble, selected.Work)
	s.Panel = clampRect(s.Panel, selected.Work)
	if migrated {
		// Persist the upgrade now: the next start must not need to migrate
		// again, and the resolved monitor identity replaces raw pixels.
		if saveErr := saveState(a.statePath, s); saveErr != nil {
			a.logf("estado: no se pudo guardar la migración (%v)", errKind(saveErr))
		}
	}
	return s
}

func (a *app) deskMonitors() []deskMonitor {
	a.stateMu.Lock()
	defer a.stateMu.Unlock()
	return append([]deskMonitor(nil), a.monitors...)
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

// persistBubbleRect stores the bubble's resting screen position. It is called
// after a drag and never during it, and saves the undocked x so a restart does
// not restore a half-hidden circle.
func (a *app) persistBubbleRect() {
	if a.bubbleHWND.Load() == 0 {
		return
	}
	r := a.bubblePersistRect()
	if !r.valid() {
		return
	}
	a.stateMu.Lock()
	a.state.Bubble = r
	// The anchor follows every owner drag: v3 identity is the monitor the
	// circle actually rests on, never the one it started on.
	a.state.Monitor = anchorFromRect(r, a.monitors)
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
	// The live resize is allowed to exceed the cap; what gets persisted must
	// not. A maximized panel is stored as its bounded normal size too, so the
	// next start never opens wider than the design intends.
	r = clampPanelSize(r, a.panelWorkArea(r), scaleFor(getDpiForWindow(hwnd), panelMaxLogicalW))
	a.stateMu.Lock()
	a.state.Panel = r
	a.stateMu.Unlock()
	a.saveState()
}

// reflowAfterDisplayChange clamps both windows into the new work areas after a
// monitor is plugged, unplugged or rescaled.
func (a *app) reflowAfterDisplayChange() {
	if a.bubbleHWND.Load() == 0 {
		return
	}
	// A dock was measured against the old work area; drop it before the new
	// clamp so the next layout is always fully valid on the new display.
	a.resetDockForDisplay()
	a.markBubbleActivity()
	a.dpi = getDpiForWindow(a.bubbleHWND.Load())
	a.bubbleSize.Store(scaleFor(a.dpi, bubbleLogicalSize))
	r := windowRectOf(a.bubbleHWND.Load())
	work := workAreaFor(point32{X: r.X + r.W/2, Y: r.Y + r.H/2})
	r.W, r.H = a.bubbleSize.Load(), a.bubbleSize.Load()
	r = clampRect(r, work)
	setWindowPos(a.bubbleHWND.Load(), hWndTopMost, r, swpNoActivate)
	a.stateMu.Lock()
	a.state.Bubble = r
	a.state.Monitor = anchorFromRect(r, a.monitors)
	a.stateMu.Unlock()
	// The sprite size follows the DPI; rebuild the cached layers for it.
	a.startBubbleAnimator()
	a.requestRedraw()
	if a.panel != nil {
		a.panel.reflow()
	}
}

// moveToMonitor is the one shared helper behind the tray submenu: it carries
// the bubble's side/ratioY anchor (not raw pixels) to the chosen monitor,
// refreshes the DPI-dependent sprite, drops the old dock geometry and re-anchors
// a visible panel, keeping it maximized on the destination when it was.
func (a *app) moveToMonitor(m deskMonitor) {
	if m.Work.W <= 0 || m.Work.H <= 0 {
		return
	}
	a.markBubbleActivity()
	a.resetDockForDisplay()
	a.dpi = m.DPI
	size := scaleFor(m.DPI, bubbleLogicalSize)
	a.bubbleSize.Store(size)

	a.stateMu.Lock()
	anchor := a.state.Monitor
	anchor.Name = m.Name
	anchor.DPI = m.DPI
	if anchor.Side != "left" && anchor.Side != "right" {
		anchor.Side = "right"
	}
	if anchor.RatioY < 0 || anchor.RatioY > 1 {
		anchor.RatioY = 0.5
	}
	bubble := bubbleRectForAnchor(anchor, m, size)
	a.state.Monitor = anchor
	a.state.Bubble = bubble
	a.stateMu.Unlock()

	if hwnd := a.bubbleHWND.Load(); hwnd != 0 {
		setWindowPos(hwnd, hWndTopMost, bubble, swpNoActivate)
	}
	if a.panel != nil {
		a.panel.moveToWorkArea(m.Work)
	}
	a.startBubbleAnimator()
	a.requestRedraw()
	a.saveState()
	// Only the device name is logged: it is not owner content.
	a.logf("pantalla: burbuja movida a %s", m.Name)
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

// panelShownOrAnimating reports a panel a capture would catch: it is visible,
// or its cell-open animation is still landing under the blob.
func (a *app) panelShownOrAnimating() bool {
	if a.panel == nil {
		return false
	}
	return a.panel.visibleNow() || a.cellBusy()
}

// noteOwnerPanel records an explicit owner show/hide of the panel, so the
// auto-retract rules stop fighting them during a computer session. The shell's
// own animation paths call showPanel/hidePanel directly and never reach here.
func (a *app) noteOwnerPanel(open bool) {
	if a.retract != nil {
		a.retract.ownerToggle(open)
	}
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

// panelVisible reports whether a finished turn is already on screen. The SSE
// loop uses it before queuing a balloon: an open panel is the answer, so no
// notification is needed.
func (a *app) panelVisible() bool {
	return a.panel != nil && a.panel.visibleNow()
}

// setTurnWorking hydrates the bubble from a snapshot's activeTurn. A reconnect
// or a shell restart must not leave the bubble "ready" while a turn runs.
func (a *app) setTurnWorking(working bool) {
	a.uiMu.Lock()
	changed := a.working != working
	a.working = working
	a.uiMu.Unlock()
	if changed {
		a.requestRedraw()
	}
}

// queueTurnNotice keeps one finished-turn announcement for the grace window.
// A second finish never replaces it; only showPanel cancels it.
func (a *app) queueTurnNotice(finish turnFinishHint) {
	if !finish.Announce || !validTurnID(finish.ID) {
		return
	}
	a.uiMu.Lock()
	now := time.Now()
	if !a.notice.queue(finish.ID, now) {
		a.uiMu.Unlock()
		return
	}
	a.notice.Outcome = finish.Outcome
	a.noticeTimer = time.AfterFunc(turnNoticeGrace, func() { a.deliverTurnNotice(now) })
	a.uiMu.Unlock()
	a.logf("desk: aviso de turno en gracia")
}

// cancelTurnNotice drops the pending announcement and returns its turn id, so
// the tray click can open that exact turn. It never logs answer text.
func (a *app) cancelTurnNotice() string {
	a.uiMu.Lock()
	id := a.notice.ID
	a.notice.cancel()
	if a.noticeTimer != nil {
		a.noticeTimer.Stop()
		a.noticeTimer = nil
	}
	a.uiMu.Unlock()
	if id != "" {
		a.dismissBalloon()
	}
	return id
}

func (a *app) pendingTurnNoticeID() string {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	return a.notice.ID
}

func (a *app) deliverTurnNotice(queuedAt time.Time) {
	a.uiMu.Lock()
	if a.notice.ID == "" || !a.notice.At.Equal(queuedAt) || a.panelVisible() {
		a.uiMu.Unlock()
		return
	}
	outcome := a.notice.Outcome
	a.notice.cancel()
	a.noticeTimer = nil
	a.uiMu.Unlock()
	a.balloon("IDUPI Desk", turnNoticeText(outcome), niifInfo)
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

func (a *app) getHover() bool {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	return a.hover
}

// --- desk signals (turns, approvals, trust) --------------------------------

// applyDeskSignal folds one stream frame into the bubble's liquid state. Only
// kinds, ids and counts are logged; the payload's text never leaves the stream.
func (a *app) applyDeskSignal(sig deskSignal) {
	// A finished turn is the safety net for a lost `computer` event: a session
	// cannot outlive its turn, so the panel comes back on done/error/abort.
	if sig.Kind == deskSignalTurn && !sig.Working && a.retract != nil {
		a.retract.turnFinished()
	}
	newApproval := false
	changed := false
	a.uiMu.Lock()
	switch sig.Kind {
	case deskSignalTurn:
		if a.working != sig.Working {
			a.working = sig.Working
			changed = true
		}
	case deskSignalApprovalPending:
		if a.approvals == nil {
			a.approvals = make(map[string]struct{})
		}
		if _, ok := a.approvals[sig.ApprovalID]; !ok {
			a.approvals[sig.ApprovalID] = struct{}{}
			changed = true
			newApproval = true
		}
	case deskSignalApprovalResolved:
		if _, ok := a.approvals[sig.ApprovalID]; ok {
			delete(a.approvals, sig.ApprovalID)
			changed = true
		}
	case deskSignalTrust:
		if a.trust != sig.TrustEnabled {
			a.trust = sig.TrustEnabled
			changed = true
		}
	}
	pending := len(a.approvals)
	a.uiMu.Unlock()
	if !changed {
		return
	}
	switch sig.Kind {
	case deskSignalTurn:
		if sig.Working {
			a.logf("desk: turno en curso")
		} else {
			a.logf("desk: turno terminado")
		}
	case deskSignalApprovalPending, deskSignalApprovalResolved:
		a.logf("desk: aprobaciones pendientes %d", pending)
	case deskSignalTrust:
		a.logTrust(sig.TrustEnabled)
	}
	if newApproval {
		if sprite := a.sprite.Load(); sprite != nil {
			sprite.splash(0.7)
		}
	}
	a.requestRedraw()
}

func (a *app) logTrust(enabled bool) {
	if enabled {
		a.logf("desk: confianza activada")
	} else {
		a.logf("desk: confianza desactivada")
	}
}

// setPendingApprovals replaces the pending set with the server's authoritative
// list after a (re)connect.
func (a *app) setPendingApprovals(ids []string) {
	next := make(map[string]struct{}, len(ids))
	for _, id := range ids {
		next[id] = struct{}{}
	}
	a.uiMu.Lock()
	newApproval := false
	for id := range next {
		if _, ok := a.approvals[id]; !ok {
			newApproval = true
		}
	}
	a.approvals = next
	pending := len(next)
	a.uiMu.Unlock()
	if newApproval {
		a.logf("desk: aprobaciones pendientes %d", pending)
		if sprite := a.sprite.Load(); sprite != nil {
			sprite.splash(0.7)
		}
	}
	a.requestRedraw()
}

func (a *app) setTrust(enabled bool) {
	a.uiMu.Lock()
	changed := a.trust != enabled
	a.trust = enabled
	a.uiMu.Unlock()
	if changed {
		a.logTrust(enabled)
		a.requestRedraw()
	}
}

// syncDeskSignals re-reads the two small endpoints after the stream connects,
// so a shell restart starts with the real approval and trust state.
func (a *app) syncDeskSignals() {
	client := newDeskSignalClient(a.cfg.BaseURL, a.token)
	ctx, cancel := context.WithTimeout(a.ctx, 5*time.Second)
	defer cancel()
	if ids, err := client.pendingApprovalIDs(ctx); err != nil {
		a.logf("desk: no se pudieron leer las aprobaciones (%v)", errKind(err))
	} else {
		a.setPendingApprovals(ids)
	}
	if trust, err := client.trustEnabled(ctx); err != nil {
		a.logf("desk: no se pudo leer el modo confianza (%v)", errKind(err))
	} else {
		a.setTrust(trust)
	}
}

// syncTheme fetches the shared theme at startup and after a reconnect. Any
// failure falls back to indigo instead of leaving a stale theme on screen; the
// recovery is driven by the stream's own reconnect loop.
func (a *app) syncTheme() {
	client := newDeskSignalClient(a.cfg.BaseURL, a.token)
	ctx, cancel := context.WithTimeout(a.ctx, 5*time.Second)
	defer cancel()
	accent, err := client.appAccent(ctx)
	if err != nil {
		a.logf("ajustes: tema no disponible (%v); uso índigo", errKind(err))
		a.applyAccent(colIndigo)
		return
	}
	a.applyAccent(accent)
}

// applyAccent stores the theme ink and repaints the bubble on a real change.
// The log line carries only the event kind, never the colour.
func (a *app) applyAccent(accent rgba) {
	if accent.a <= 0 {
		accent = colIndigo
	}
	accent = withAlpha(accent, 1)
	a.uiMu.Lock()
	changed := a.accent != accent
	a.accent = accent
	a.uiMu.Unlock()
	if changed {
		a.logf("ajustes: tema actualizado")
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

// bubbleOptionsLocked builds the sprite options; the caller holds uiMu.
func (a *app) bubbleOptionsLocked() bubbleOptions {
	flash := a.flash
	if !a.flashEnd.IsZero() && time.Now().After(a.flashEnd) {
		flash = flashNone
	}
	state := bubbleReady
	switch a.status {
	case serverOffline, serverUnauthorized:
		state = bubbleUnavailable
	case serverOnline:
		switch {
		case a.controlling:
			// The agent is driving the PC: the owner must notice it even while
			// an approval or a turn is also in flight.
			state = bubbleControlling
		case len(a.approvals) > 0:
			state = bubbleNeedsYou
		case a.working:
			state = bubbleWorking
		}
	}
	// A waiting approval is itself a badge: the owner must see it even when no
	// separate notification arrived, and even while another state owns the ring.
	badge := a.unread
	if len(a.approvals) > 0 && badge < 1 {
		badge = 1
	}
	return bubbleOptions{
		Hover:     a.hover,
		Unread:    badge,
		Status:    a.status,
		Flash:     flash,
		Shadow:    true,
		State:     state,
		Trust:     a.trust,
		Logo:      true,
		DockRight: a.bubbleDockRight(),
		Accent:    a.accent,
	}
}

// bubbleFrameStateNow is read by the animation goroutine every tick. The panel
// pointer is set once at startup (see run), before the animator exists.
func (a *app) bubbleFrameStateNow() bubbleFrameState {
	a.uiMu.Lock()
	opts := a.bubbleOptionsLocked()
	a.uiMu.Unlock()
	return bubbleFrameState{opts: opts, panelOpen: a.panelOpenNow()}
}

func (a *app) requestRedraw() {
	if sprite := a.sprite.Load(); sprite != nil {
		sprite.wake()
	}
	a.postBubbleRedraw()
}

// postBubbleRedraw asks the window thread to upload the newest frame. The
// animator calls it after publishing, without waking itself again.
func (a *app) postBubbleRedraw() {
	if hwnd := a.bubbleHWND.Load(); hwnd != 0 {
		procPostMessageW.Call(hwnd, msgRedraw, 0, 0)
	}
}

// drawBubble must run on the thread that created the bubble window. It copies
// the newest frame out of the animator under its lock and uploads outside it,
// so a slow upload never blocks the next raster.
func (a *app) drawBubble() {
	sprite := a.sprite.Load()
	if sprite == nil || a.bubbleHWND.Load() == 0 {
		return
	}
	var frame []byte
	sprite.withReadyFrame(func(f []byte) {
		if cap(a.uploadBuf) < len(f) {
			a.uploadBuf = make([]byte, len(f))
		}
		a.uploadBuf = a.uploadBuf[:len(f)]
		copy(a.uploadBuf, f)
		frame = a.uploadBuf
	})
	if frame != nil {
		a.uploadBubble(frame)
	}
}

// startBubbleAnimator (re)builds the frame driver for the current DPI size.
func (a *app) startBubbleAnimator() {
	a.stopBubbleAnimator()
	animator := newBubbleAnimator(int(a.bubbleSize.Load()),
		a.postBubbleRedraw,
		func() bool {
			hwnd := a.bubbleHWND.Load()
			return !a.quitting.Load() && hwnd != 0 && isWindowVisible(hwnd)
		},
		a.bubbleFrameStateNow,
	)
	a.sprite.Store(animator)
	animator.start()
}

func (a *app) stopBubbleAnimator() {
	if animator := a.sprite.Swap(nil); animator != nil {
		animator.stopAnimator()
	}
}

// dragBubble passes the window movement's inertia to the liquid.
func (a *app) dragBubble(dx, dy, dt float64) {
	if sprite := a.sprite.Load(); sprite != nil {
		sprite.drag(dx, dy, dt)
	}
}

// --- panel actions ----------------------------------------------------------

// togglePanel is the single click/tray/hotkey entry point. source names the
// origin for the one log line this path always writes, so a future report can
// tell a bubble click from a hotkey repeat without logging any content.
func (a *app) togglePanel(source string) {
	if a.panel == nil {
		a.logf("panel: alternar origen=%s resultado=sin-panel", source)
		return
	}
	// Debounce first: an instant show/hide has no busy period, so a bouncing
	// or doubled click would flash the panel open and shut again.
	nowMillis := time.Now().UnixMilli()
	if toggleDebounced(a.lastToggleMillis.Load(), nowMillis) {
		a.logf("panel: alternar origen=%s resultado=animacion", source)
		return
	}
	a.lastToggleMillis.Store(nowMillis)
	// A transition is already moving the panel; a second toggle within its
	// ~380 ms would race the reveal/hide half-way through.
	decision := decidePanelToggle(a.panel.active(), a.cellBusy(), a.panel.visibleNow())
	a.logf("panel: alternar origen=%s resultado=%s", source, decision.label())
	switch decision {
	case panelToggleWait:
		// Not ready yet (or failed): showPanel waits for readiness and reports
		// a real failure with the install hint.
		a.noteOwnerPanel(true)
		a.showPanel()
	case panelToggleShow:
		a.noteOwnerPanel(true)
		a.showPanel()
	case panelToggleHide:
		a.noteOwnerPanel(false)
		a.hidePanel()
	}
}

func (a *app) showPanel() {
	if a.panel == nil {
		return
	}
	// An opened panel is the result: nothing may arrive later from a queued
	// finished-turn balloon, and its badge has no meaning any more.
	a.cancelTurnNotice()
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
	if a.cellBusy() {
		return
	}
	wasVisible := a.panel.visibleNow()
	// Expanding undocks first, like the phone: the panel anchors to a fully
	// visible circle, never to a half-hidden one.
	a.undockNow()
	a.markBubbleActivity()
	if !wasVisible && a.startCellOpen() {
		a.setUnread(0)
		a.updateTrayTip()
		return
	}
	a.panel.show()
	if !wasVisible {
		if sprite := a.sprite.Load(); sprite != nil {
			// The water pours out as the floating window takes it.
			sprite.panelOpened()
		}
	}
	a.setUnread(0)
	a.updateTrayTip()
}

// hidePanel hides the panel, through the cell animation when one can run. It
// reports whether a visible panel was actually sent away; the retract state
// machine books a reopen only for a hide it really performed.
func (a *app) hidePanel() bool {
	if a.panel == nil {
		return false
	}
	if a.cellBusy() {
		return false
	}
	wasVisible := a.panel.visibleNow()
	if wasVisible && a.startCellClose() {
		// A fresh idle window starts at close: the circle does not dive back
		// the instant the panel disappears.
		a.markBubbleActivity()
		a.updateTrayTip()
		return true
	}
	a.panel.hide()
	// A fresh idle window starts at close: the circle does not dive back the
	// instant the panel disappears.
	a.markBubbleActivity()
	if wasVisible {
		if sprite := a.sprite.Load(); sprite != nil {
			// The window flows back into the orb with a soft ripple.
			sprite.panelClosed()
		}
	}
	a.updateTrayTip()
	return wasVisible
}

// startCellOpen freezes the split geometry and launches the overlay. It
// returns false whenever the instant path must be used: overlay unavailable,
// Windows animations off, or a rect that cannot be trusted.
func (a *app) startCellOpen() bool {
	if a.cell == nil || a.panel == nil {
		return false
	}
	hwnd := a.panel.handle()
	if hwnd == 0 || a.bubbleHWND.Load() == 0 {
		return false
	}
	target, ok := a.panelAnchorRect(hwnd)
	bubble := windowRectOf(a.bubbleHWND.Load())
	if !ok || !bubble.valid() || !target.valid() {
		return false
	}
	dpi := getDpiForWindow(hwnd)
	spec := cellSpec{Direction: cellSplit, Bubble: bubble, Panel: target, DPI: dpi}
	hooks := cellHooks{
		Drain: func() {
			if a.cell != nil {
				// Hold the drained target until the panel's window is up: the
				// panel is not "visible" yet during the pinch-to-reveal gap.
				a.cell.sealed.Store(true)
			}
			if sprite := a.sprite.Load(); sprite != nil {
				// The bubble pours its water into the detached blob.
				sprite.panelOpened()
			}
		},
		Reveal: func() {
			// The panel lands exactly on the rect the blob inflated into.
			a.panel.showAnchored(target)
			if a.cell != nil {
				// The window itself now holds the drained level.
				a.cell.sealed.Store(false)
			}
			a.updateTrayTip()
		},
	}
	return a.cell.start(spec, cellBoundsFor(bubble, target, dpi), a.cellAccent(), hooks)
}

// startCellClose freezes the merge geometry and launches the overlay. The
// runner hides the panel behind the first blob frame itself.
func (a *app) startCellClose() bool {
	if a.cell == nil || a.panel == nil {
		return false
	}
	hwnd := a.panel.handle()
	if hwnd == 0 || a.bubbleHWND.Load() == 0 {
		return false
	}
	panelRect := windowRectOf(hwnd)
	bubble := windowRectOf(a.bubbleHWND.Load())
	if !panelRect.valid() || !bubble.valid() {
		return false
	}
	dpi := getDpiForWindow(hwnd)
	spec := cellSpec{Direction: cellMerge, Bubble: bubble, Panel: panelRect, DPI: dpi}
	hooks := cellHooks{
		HideSource: func() {
			// The blob covers the exact panel rect before the window drops.
			a.panel.hide()
			a.updateTrayTip()
		},
		Absorb: func() {
			if a.cell != nil {
				// The merge landed: the bubble may rise now, while the blob
				// is still fading over it.
				a.cell.sealed.Store(false)
			}
			if sprite := a.sprite.Load(); sprite != nil {
				// The window flows back into the orb with a soft ripple.
				sprite.panelClosed()
			}
		},
	}
	return a.cell.start(spec, cellBoundsFor(bubble, panelRect, dpi), a.cellAccent(), hooks)
}

// anchorPanelIfVisible keeps the open panel glued to the bubble while the owner
// drags it or the bubble is snapped/docked.
func (a *app) anchorPanelIfVisible() {
	if a.panel != nil {
		a.panel.anchorIfVisible()
	}
}

// panelWorkArea is the work area of the monitor that holds the bubble.
func (a *app) panelWorkArea(bubble rect) rect {
	work := workAreaFor(point32{X: bubble.X + bubble.W/2, Y: bubble.Y + bubble.H/2})
	if work.W <= 0 || work.H <= 0 {
		work = primaryWorkArea()
	}
	return work
}

// panelAnchorRect places the panel for its CURRENT size: beside the bubble on
// the side away from the nearest edge, horizontally interpolated and clamped to
// the work area. The panel never covers the visible circle.
func (a *app) panelAnchorRect(panelHWND uintptr) (rect, bool) {
	if a.bubbleHWND.Load() == 0 || panelHWND == 0 {
		return rect{}, false
	}
	bubble := windowRectOf(a.bubbleHWND.Load())
	if !bubble.valid() {
		return rect{}, false
	}
	size := windowRectOf(panelHWND)
	if !size.valid() || size.W < 200 || size.H < 200 {
		return rect{}, false
	}
	work := a.panelWorkArea(bubble)
	if work.W <= 0 || work.H <= 0 {
		return rect{}, false
	}
	if size.W > work.W {
		size.W = work.W
	}
	if size.H > work.H {
		size.H = work.H
	}
	dpi := getDpiForWindow(panelHWND)
	margin := scaleFor(dpi, panelMarginLogical)
	gap := scaleFor(dpi, panelGapLogical)
	x, y := anchoredPanelRect(bubble, size.W, size.H, work, margin, gap)
	r := rect{X: x, Y: y, W: size.W, H: size.H}
	if a.panel != nil {
		r = a.panel.anchorWithDock(r, work)
	}
	return r, true
}

// panelInitialRect is the panel geometry at creation or first show. The
// persisted panel SIZE is honoured (a panel the owner resized stays resized),
// but its position is always anchored beside the bubble: the persisted
// position no longer overrides the attachment.
func (a *app) panelInitialRect(panelHWND uintptr) rect {
	dpi := getDpiForWindow(panelHWND)
	size := a.stateSnapshot().Panel
	if !size.valid() || size.W < 200 || size.H < 200 {
		size = rect{W: scaleFor(dpi, panelLogicalW), H: scaleFor(dpi, panelLogicalH)}
	}
	bubble := windowRectOf(a.bubbleHWND.Load())
	work := primaryWorkArea()
	if bubble.valid() {
		work = a.panelWorkArea(bubble)
	}
	size = clampPanelSize(size, work, scaleFor(dpi, panelMaxLogicalW))
	if work.W <= 0 || work.H <= 0 {
		return size
	}
	if bubble.valid() {
		margin := scaleFor(dpi, panelMarginLogical)
		gap := scaleFor(dpi, panelGapLogical)
		x, y := anchoredPanelRect(bubble, size.W, size.H, work, margin, gap)
		return rect{X: x, Y: y, W: size.W, H: size.H}
	}
	return rect{
		X: work.X + (work.W-size.W)/2,
		Y: work.Y + (work.H-size.H)/2,
		W: size.W,
		H: size.H,
	}
}

// placePanel moves the panel to its anchored spot for its current size. The
// placement mutex keeps a drag/slide re-anchor from interleaving with the show
// path on another thread.
func (a *app) placePanel(panelHWND uintptr) {
	a.placeMu.Lock()
	defer a.placeMu.Unlock()
	r, ok := a.panelAnchorRect(panelHWND)
	if !ok {
		r = a.panelInitialRect(panelHWND)
	}
	setWindowPos(panelHWND, 0, r, swpNoZOrder|swpNoActivate)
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
			// The snapshot names the server process. A different boot id than
			// the one the loaded page reported means the page kept the
			// previous server's JS and must reload.
			if boot, ok := classifyBootID(f); ok && a.panel != nil {
				a.panel.onServerBoot(boot)
			}
			// The shared theme arrives on `settings` frames and in a fresh
			// snapshot; applying it recolours the water on the next frame.
			if accent, ok := classifyThemeSettings(f); ok {
				a.applyAccent(accent)
			}
			// The computer-control state is its own signal: it decides the
			// sky-blue ring and the tray tooltip. It also drives the panel
			// auto-retract (R10).
			if active, ok := classifyComputer(f); ok {
				a.setControlling(active)
				if a.retract != nil {
					a.retract.computer(active)
				}
				if !active {
					a.hideAgentPointer()
				}
			}
			if px, py, pActive, ok := classifyComputerPointer(f); ok && pActive {
				a.showAgentPointer(px, py)
			}
			// A snapshot is authoritative after a reconnect or a shell restart:
			// never show a "ready" bubble in the middle of a running turn.
			if working, ok := classifySnapshotTurn(f); ok {
				a.setTurnWorking(working)
			}
			// Turn/approval/trust frames move the liquid; the notification
			// frames move the badge. Both are classified independently.
			if sig := classifyDeskSignal(f); sig.Kind != deskSignalNone {
				a.applyDeskSignal(sig)
			}
			hint := classifyNotificationForPanel(f, a.panelVisible())
			if hint.TurnFinish.Announce {
				a.queueTurnNotice(hint.TurnFinish)
			}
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
				// The stream only reports changes; fetch the current pending
				// approvals, trust mode and theme so a reconnect starts in
				// step.
				go a.syncDeskSignals()
				go a.syncTheme()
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
	if sprite := a.sprite.Load(); sprite != nil {
		sprite.splash(0.6)
	}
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
