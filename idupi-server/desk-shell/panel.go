//go:build windows

package main

import (
	"encoding/json"
	"os"
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"
	"unsafe"

	webview2 "github.com/jchv/go-webview2"
	"github.com/jchv/go-webview2/webviewloader"
)

// panel is the WebView2 window that hosts http://127.0.0.1:<port>/desk. It
// lives on its own locked OS thread (WebView2 requires an STA UI thread) and is
// created hidden; the bubble, tray and hotkey only show/hide it and ask it to
// navigate through webview.Dispatch, which marshals work back onto that thread.

type panel struct {
	app *app

	mu        sync.Mutex
	webview   webview2.WebView
	hwnd      uintptr
	prevProc  uintptr
	childHWND uintptr // WebView2 controller child, subclassed for edge hit-tests
	childProc uintptr // its previous window procedure
	visible   bool
	desired   string // "", "desk", "offline", "unauthorized"
	running   bool
	failure   string

	build    uint32
	chrome   panelChromePlan
	backdrop panelBackdrop
	geometry panelDockGeometry
	// captureExpanded records that the capture overlay maximized the panel,
	// so closing it restores the owner's layout and never flips it.
	captureExpanded bool

	ready     chan struct{}
	readyOnce sync.Once

	// Load watchdog (R6): the page must report `ready` after every navigation
	// to /desk; pageBoot is the server boot id the current document reported,
	// compared against each stream snapshot to detect a server restart.
	watch      panelLoadWatch
	watchTimer *time.Timer
	watchGen   int
	pageBoot   string
}

var activePanel *panel

func (a *app) startPanel() {
	p := &panel{app: a, ready: make(chan struct{})}
	a.panel = p
	go p.run()
}

func (p *panel) markReady() {
	p.readyOnce.Do(func() { close(p.ready) })
}

func (p *panel) setFailure(msg string) {
	p.mu.Lock()
	p.failure = msg
	p.mu.Unlock()
	p.app.logf("panel: %s", msg)
	p.markReady()
}

func (p *panel) failureReason() string {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.failure
}

func (p *panel) active() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.running && p.hwnd != 0
}

func (p *panel) visibleNow() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.visible
}

func (p *panel) run() {
	runtime.LockOSThread()
	defer p.markReady()

	// The glass plan is decided before the runtime or the controller exists:
	// WebView2 reads WEBVIEW2_DEFAULT_BACKGROUND_COLOR once, when it creates the
	// controller. Setting it before any WebView2 call guarantees the transparent
	// (or opaque on Windows 10) host background is in effect from the start.
	p.build = windowsBuildNumber()
	p.chrome = planPanelChrome(p.build)
	p.backdrop = p.app.cfg.Backdrop
	backgroundKind := "oscuro"
	if p.chrome.Background == webviewBackgroundTransparent {
		backgroundKind = "transparente"
	}
	if err := os.Setenv(webviewBackgroundEnv, p.chrome.Background); err != nil {
		p.app.logf("panel: fondo webview sin configurar (%v)", errKind(err))
	} else {
		p.app.logf("panel: fondo webview %s", backgroundKind)
	}

	// Documented WebView2 runtime check: the loader reports the installed
	// Evergreen runtime version, and an empty version means it is absent. This
	// runs before creating a window so the failure is a readable message, not a
	// blank frame.
	version, err := webviewloader.GetInstalledVersion()
	if err != nil {
		p.setFailure("No se pudo comprobar el runtime de WebView2 (" + errKind(err) + ").")
		return
	}
	if strings.TrimSpace(version) == "" {
		p.setFailure("El runtime de Microsoft Edge WebView2 no está instalado.")
		return
	}
	p.app.logf("webview2: runtime %s", version)

	w := webview2.NewWithOptions(webview2.WebViewOptions{
		DataPath:  p.app.webviewDataDir(),
		AutoFocus: true,
		WindowOptions: webview2.WindowOptions{
			// No native title: the panel draws its own header. It is cleared
			// again after Init in case the binding touched it.
			Title:  "",
			Width:  1, // created hidden; real geometry is applied below
			Height: 1,
		},
	})
	if w == nil {
		p.setFailure("No se pudo iniciar WebView2. Revisa el runtime instalado.")
		return
	}

	hwnd := uintptr(w.Window())
	p.mu.Lock()
	p.webview = w
	p.hwnd = hwnd
	p.running = true
	p.mu.Unlock()
	activePanel = p

	// The binding creates the window visible, so it already flashed its
	// creation frame. Ask for immersive dark mode right away, before the panel
	// is restyled, hidden and shown again: DWM composes the caption and the
	// system backdrop from this variant.
	if p.chrome.DarkMode {
		p.app.logf("panel: modo oscuro temprano=%t", applyPanelDarkMode(hwnd, p.build))
	}

	p.installChrome(hwnd)
	_ = w.Bind("idupiRetry", func() {
		p.app.logf("panel: reintento manual")
		p.app.wakeProbe()
	})
	// The frameless title bar talks to the shell through this one channel:
	// hide, drag and maximize. Unknown payloads are ignored and never logged.
	_ = w.Bind("idupiPanelMessage", func(raw string) {
		msg := parsePanelMessageDetails(raw)
		switch msg.kind {
		case panelMessageReady:
			p.notePageReady(msg.boot)
		case panelMessageHide:
			p.app.noteOwnerPanel(false)
			p.app.hidePanel()
		case panelMessageShow:
			// The page hides the panel for a moment (a frozen capture must not
			// include it) and asks for it back; the owner's intent is "open".
			p.app.noteOwnerPanel(true)
			p.app.showPanel()
		case panelMessageDictateStart:
			p.app.startDictation(msg.continuous)
		case panelMessageDictateStop:
			p.app.stopDictation()
		case panelMessageDictatePause:
			p.app.pauseDictation()
		case panelMessageDictateResume:
			p.app.resumeDictation()
		case panelMessageCaptureBegin:
			p.expandForCapture()
		case panelMessageCaptureEnd:
			p.restoreAfterCapture()
		case panelMessageCaptureOverlay:
			p.app.startCaptureOverlay(msg.path)
		case panelMessageDrag:
			p.beginDrag()
		case panelMessageMaximize:
			p.toggleMaximize()
		}
	})
	w.Init(panelInitScript(p.app.token()))
	// The panel has no native title (the page draws its own header), so drop
	// the creation title as well; the tray tooltip keeps the product name.
	clearWindowTitle(hwnd)
	showWindow(hwnd, swHide)
	p.app.logf("panel: listo")

	// If the probe already finished before WebView2 was ready, catch up now.
	if status := p.app.getStatus(); status != serverUnknown {
		p.syncContent(status, true)
	}

	w.Run()

	p.disarmLoadWatch()
	p.mu.Lock()
	p.hwnd = 0
	p.running = false
	p.webview = nil
	p.mu.Unlock()
}

// installChrome gives the panel a frameless tool-window identity (no caption,
// no taskbar/Alt-Tab entry), its icon, a minimum size, the persisted geometry,
// the glass attributes and the close-hide subclass.
func (p *panel) installChrome(hwnd uintptr) {
	// The library creates the window visible; hide it before restyling so the
	// old caption frame never flashes over the glass.
	showWindow(hwnd, swHide)

	// Subclass before touching the style: every restyle below sends
	// WM_NCCALCSIZE and WM_NCHITTEST, and we want our handlers to answer them.
	prev, _, _ := procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlpWndProc), syscall.NewCallback(panelWndProc))
	p.prevProc = prev

	exStyle, _, _ := procGetWindowLongPtrW.Call(hwnd, winLongIndex(gwlExStyle))
	procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlExStyle), exStyle|wsExToolWindow)
	// Drop the caption, system menu and dialog frame by replacing the whole
	// style: WS_POPUP + WS_THICKFRAME (plus any visibility bit already set) is
	// frameless and keeps the resizing semantics. Its visible non-client band
	// is removed in WM_NCCALCSIZE, so DWM's rounded corners and backdrop are
	// the only chrome left.
	currentStyle, _, _ := procGetWindowLongPtrW.Call(hwnd, winLongIndex(gwlStyle))
	procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlStyle), panelWindowStyle(currentStyle))
	clearWindowTitle(hwnd)

	iconSize := int(metric(smCxSmIcon))
	if iconSize <= 0 {
		iconSize = 16
	}
	icon := createMessageIcon(iconSize, renderIcon(iconSize))
	if icon != 0 {
		procSendMessageW.Call(hwnd, wmSetIcon, iconBig, icon)
		procSendMessageW.Call(hwnd, wmSetIcon, iconSmall, icon)
	}

	// The panel's persisted size is reused, but its position comes from the
	// bubble anchor: the persisted position never decides where it opens.
	r := p.app.panelInitialRect(hwnd)
	setWindowPos(hwnd, 0, r, swpNoZOrder|swpNoActivate|swpFrameChanged)

	// Best-effort glass: an attribute the running build does not know about
	// simply fails, leaving the plain dark frameless panel. Only outcome kinds
	// are logged, never API text.
	out := applyPanelChrome(hwnd, p.build, p.backdrop, p.chrome)
	p.app.logf("panel: cristal oscuro=%t tema=%t esquinas=%t fondo=%t material=%s marco=%t",
		out.Dark, out.Theme, out.Corners, out.Backdrop, p.backdrop, out.Frame)
	// Force a frame/NC recalc so WM_NCCALCSIZE applies the empty non-client
	// area and the extended frame/backdrop repaint even though the window was
	// created visible a moment ago.
	setWindowPos(hwnd, 0, r, swpNoZOrder|swpNoActivate|swpFrameChanged|swpNoMove|swpNoSize)

	// The WebView2 child covers the whole client area now that the frame is
	// gone. Subclass it so the outer resize band can step aside (HTTRANSPARENT)
	// and let this window's WM_NCHITTEST start the resize.
	p.installChildHitTest(hwnd)
}

// beginDrag starts the native window move for a drag message from the page's
// custom title bar. ReleaseCapture is required because WebView2 holds the
// mouse capture while the host message arrives.
func (p *panel) beginDrag() {
	p.mu.Lock()
	hwnd := p.hwnd
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	procReleaseCapture.Call()
	procSendMessageW.Call(hwnd, wmNCLButtonDown, htCaption, 0)
}

func panelWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	p := activePanel
	if p == nil || p.prevProc == 0 {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	switch msg {
	case wmNCCalcSize:
		// wParam TRUE asks for the client area; returning 0 makes it the whole
		// window, removing the top band and the resize border strip. wParam
		// FALSE keeps the default calculation.
		if panelRemovesNonClient(wp) {
			return 0
		}
	case wmEraseBkgnd:
		p.eraseBackground(hwnd, wp)
		return 1
	case wmNCHitTest:
		if code, ok := p.hitTestAt(hwnd, lp); ok {
			return code
		}
	case wmClose:
		// The close button hides the panel instead of destroying the WebView,
		// so reopening is instant. On quit the flag lets the real close through.
		if !p.app.quitting.Load() {
			p.app.noteOwnerPanel(false)
			p.app.hidePanel()
			return 0
		}
	case wmGetMinMaxInfo:
		// Copy through RtlMoveMemory instead of casting lParam to a Go
		// pointer: Win32 handed us an address, not a live Go object.
		var mmi minMaxInfo
		copyFromPtr(unsafe.Pointer(&mmi), lp, unsafe.Sizeof(mmi))
		dpi := getDpiForWindow(hwnd)
		mmi.PtMinTrackSize = point32{
			X: scaleFor(dpi, 360),
			Y: scaleFor(dpi, 520),
		}
		copyToPtr(lp, unsafeBytes(&mmi))
		return 0
	case wmExitSizeMove:
		p.app.persistPanelRect(hwnd)
	}
	r, _, _ := procCallWindowProcW.Call(p.prevProc, hwnd, msg, wp, lp)
	if msg == wmWindowPosChanged && p.visibleNow() {
		// Windows copies the client surface into the new position/size. The
		// frameless panel has no opaque background and its page is
		// translucent, so that preserved copy leaves the previous window's
		// frame painted under the page as ghost lines. Invalidate the whole
		// window, not just the newly exposed band, so eraseBackground clears
		// it before the next composition.
		p.settleSurface(hwnd)
	}
	return r
}

// eraseBackground fills the whole client with the DWM extended-frame glass
// key. The panel class deliberately has no background brush (panel_glass.go),
// so without this fill a WM_ERASEBKGND leaves the preserved surface in place.
func (p *panel) eraseBackground(hwnd, hdc uintptr) {
	if hwnd == 0 || hdc == 0 {
		return
	}
	r := clientRectOf(hwnd)
	brush, _, _ := procGetStockObject.Call(blackBrush)
	procFillRect.Call(hdc, uintptr(unsafe.Pointer(&r)), brush)
}

// settleSurface forces a full-window erase and frame repaint after a move or
// resize. RedrawWindow with a NULL rect invalidates the whole client; the
// subsequent WM_PAINT erases it through eraseBackground.
func (p *panel) settleSurface(hwnd uintptr) {
	if hwnd == 0 {
		return
	}
	procRedrawWindow.Call(hwnd, 0, 0, uintptr(rdwInvalidate|rdwErase|rdwFrame))
}

// hitTestAt converts a WM_NCHITTEST screen point to client coordinates and
// classifies it against the DPI-scaled resize band.
func (p *panel) hitTestAt(hwnd, lp uintptr) (uintptr, bool) {
	if hwnd == 0 {
		return 0, false
	}
	pt := screenToClient(hwnd, pointFromLParam(lp))
	r := clientRectOf(hwnd)
	width, height := r.Right-r.Left, r.Bottom-r.Top
	if width <= 0 || height <= 0 {
		return 0, false
	}
	edge := panelResizeEdge(getDpiForWindow(hwnd))
	return panelHitTest(pt.X, pt.Y, width, height, edge), true
}

// installChildHitTest subclasses the WebView2 controller child window. Because
// the child is sized to the full client area, it receives WM_NCHITTEST for the
// resize band first; panelChildWndProc reports HTTRANSPARENT there so the parent
// window's handler can start the resize. Everything else reaches the child
// untouched.
func (p *panel) installChildHitTest(hwnd uintptr) {
	child, _, _ := procGetWindow.Call(hwnd, uintptr(gwChild))
	if child == 0 {
		p.app.logf("panel: ventana hija de WebView2 no encontrada")
		return
	}
	prev, _, _ := procSetWindowLongPtrW.Call(child, winLongIndex(gwlpWndProc), syscall.NewCallback(panelChildWndProc))
	p.childHWND = child
	p.childProc = prev
	if prev == 0 {
		p.app.logf("panel: no se pudo enganchar el hit-test de la ventana hija")
	}
}

func panelChildWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	p := activePanel
	if p == nil {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	if msg == wmNCHitTest && p.childProc != 0 {
		if code, ok := p.hitTestAt(p.hwnd, lp); ok && code != htClient {
			// Let the system continue the hit-test with the window below this
			// one (the panel) so its WM_NCHITTEST can return the resize code.
			return htTransparent
		}
	}
	if p.childProc != 0 {
		r, _, _ := procCallWindowProcW.Call(p.childProc, hwnd, msg, wp, lp)
		return r
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

// show reveals the panel and makes sure it is showing the right document.
func (p *panel) show() {
	status := p.app.getStatus()
	// A document still waiting for its ready handshake is re-navigated on
	// open, so a load that failed while hidden recovers instead of showing a
	// black page.
	p.syncContent(status, p.loadPending())
	p.mu.Lock()
	hwnd := p.hwnd
	p.visible = true
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	// Open FROM the bubble: place (or re-place) the window every time it is
	// shown, so a moved bubble never leaves the panel centred or behind.
	p.app.placePanel(hwnd)
	showWindow(hwnd, swShowNormal)
	procSetForegroundWindow.Call(hwnd)
	p.notifyPageVisibility(true)
}

// showAnchored reveals the panel at a rect the caller already computed, so the
// cell-division blob and the window land on exactly the same rounded rect
// instead of the panel being re-anchored a second time.
func (p *panel) showAnchored(r rect) {
	if !r.valid() {
		p.show()
		return
	}
	status := p.app.getStatus()
	p.syncContent(status, p.loadPending())
	p.mu.Lock()
	hwnd := p.hwnd
	p.visible = true
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	setWindowPos(hwnd, 0, r, swpNoZOrder|swpNoActivate)
	showWindow(hwnd, swShowNormal)
	procSetForegroundWindow.Call(hwnd)
	p.notifyPageVisibility(true)
}

// handle returns the panel's window handle (0 while WebView2 is not ready).
func (p *panel) handle() uintptr {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.hwnd
}

func (p *panel) hide() {
	p.mu.Lock()
	hwnd := p.hwnd
	p.visible = false
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	p.app.persistPanelRect(hwnd)
	showWindow(hwnd, swHide)
	p.notifyPageVisibility(false)
}

// notifyPageVisibility tells the page whether its window is really on screen.
// WebView2 keeps reporting a hidden window as visible, so its requestAnimationFrame
// water animation would otherwise keep rendering at 60 fps while the panel is
// hidden behind a capture or the bubble.
func (p *panel) notifyPageVisibility(visible bool) {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	flag := "false"
	if visible {
		flag = "true"
	}
	w.Dispatch(func() {
		w.Eval("window.idupiPanelVisibility && window.idupiPanelVisibility(" + flag + ")")
	})
}

func (p *panel) persistRect() {
	p.mu.Lock()
	hwnd := p.hwnd
	p.mu.Unlock()
	if hwnd != 0 {
		p.app.persistPanelRect(hwnd)
	}
}

func (p *panel) destroy() {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w != nil {
		w.Destroy()
	}
}

func (p *panel) reflow() {
	p.mu.Lock()
	hwnd := p.hwnd
	visible := p.visible
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	if visible {
		// Follow the bubble/display; the anchor already clamps to the new work
		// area with its margin.
		p.app.placePanel(hwnd)
		return
	}
	// Hidden: re-seat it so the next show starts from a valid geometry.
	setWindowPos(hwnd, 0, p.app.panelInitialRect(hwnd), swpNoZOrder|swpNoActivate)
}

// anchorIfVisible re-glues the panel to the bubble after the bubble moved.
func (p *panel) anchorIfVisible() {
	p.mu.Lock()
	hwnd := p.hwnd
	visible := p.visible
	p.mu.Unlock()
	if hwnd != 0 && visible {
		p.app.placePanel(hwnd)
	}
}

// anchorWithDock preserves maximize across bubble/display re-anchors. The
// caller computes the ordinary anchored candidate and its monitor work area.
func (p *panel) anchorWithDock(candidate, work rect) rect {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.geometry.anchorRect(candidate, work)
}

// stopSpeech tells the loaded page to cancel any spoken answer. The page hook
// is optional, so an older page simply ignores it.
func (p *panel) stopSpeech() {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	w.Dispatch(func() { w.Eval("window.idupiStopSpeech && window.idupiStopSpeech()") })
}

// evalDictation delivers one recognizer state line to the page hook. An older
// page without it simply ignores the call.
func (p *panel) evalDictation(payload string) {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	w.Dispatch(func() {
		w.Eval("window.idupiDictation && window.idupiDictation(" + payload + ")")
	})
}

// evalCaptureResult hands the native overlay's choice back to the page. The
// panel is still hidden at this point; the page decides when to show it.
func (p *panel) evalCaptureResult(selection rect, ok bool) {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	payload := map[string]any{"cancelled": !ok}
	if ok {
		payload["x"] = selection.X
		payload["y"] = selection.Y
		payload["width"] = selection.W
		payload["height"] = selection.H
	}
	raw, err := json.Marshal(payload)
	if err != nil {
		return
	}
	w.Dispatch(func() {
		w.Eval("window.idupiCaptureResult && window.idupiCaptureResult(" + string(raw) + ")")
	})
}

// moveToWorkArea re-places a visible panel beside the (already moved) bubble
// on the destination monitor. A maximized panel stays maximized there; a
// hidden one is simply placed on its next show, which reads the bubble.
func (p *panel) moveToWorkArea(work rect) {
	if work.W <= 0 || work.H <= 0 {
		return
	}
	p.mu.Lock()
	hwnd, visible := p.hwnd, p.visible
	p.mu.Unlock()
	if hwnd == 0 || !visible {
		return
	}
	p.app.placeMu.Lock()
	candidate := p.app.panelInitialRect(hwnd)
	next := p.anchorWithDock(candidate, work)
	if next.valid() {
		setWindowPos(hwnd, 0, next, swpNoZOrder|swpNoActivate)
	}
	p.app.placeMu.Unlock()
	p.app.persistPanelRect(hwnd)
}

func panelMonitorWorkArea(panelRect rect) rect {
	work := workAreaFor(point32{X: panelRect.X + panelRect.W/2, Y: panelRect.Y + panelRect.H/2})
	if work.W <= 0 || work.H <= 0 {
		return primaryWorkArea()
	}
	return work
}

func (p *panel) toggleMaximize() bool {
	if p.app.cellBusy() {
		return false
	}
	p.app.placeMu.Lock()
	p.mu.Lock()
	hwnd, visible := p.hwnd, p.visible
	p.mu.Unlock()
	if hwnd == 0 || !visible {
		p.app.placeMu.Unlock()
		return false
	}
	current := windowRectOf(hwnd)
	changed := false
	if current.valid() {
		p.mu.Lock()
		next := p.geometry.toggleMaximize(current, panelMonitorWorkArea(current))
		p.mu.Unlock()
		if next.valid() {
			setWindowPos(hwnd, 0, next, swpNoZOrder|swpNoActivate)
			changed = true
		}
	}
	p.app.placeMu.Unlock()
	p.app.persistPanelRect(hwnd)
	return changed
}

// expandForCapture fills the monitor while the capture overlay is open so the
// frozen image is read at full size. An already maximized panel is left alone.
func (p *panel) expandForCapture() {
	p.mu.Lock()
	already := p.geometry.maximized || p.captureExpanded
	p.mu.Unlock()
	if already {
		return
	}
	if p.toggleMaximize() {
		p.mu.Lock()
		p.captureExpanded = true
		p.mu.Unlock()
	}
}

// restoreAfterCapture puts the owner's layout back exactly once.
func (p *panel) restoreAfterCapture() {
	p.mu.Lock()
	expanded := p.captureExpanded
	p.captureExpanded = false
	p.mu.Unlock()
	if expanded {
		p.toggleMaximize()
	}
}

// --- load watchdog ----------------------------------------------------------

// armLoadWatch starts expecting a ready handshake after a navigation to /desk.
// A normal navigation starts the backoff over; the watchdog keeps its own
// counter across its retries (see watchTick).
func (p *panel) armLoadWatch() {
	p.mu.Lock()
	p.watch = panelLoadWatch{}
	// The previous document is being replaced; its reported boot id no longer
	// describes what is on screen.
	p.pageBoot = ""
	wait := p.watch.navigated()
	p.watchGen++
	gen := p.watchGen
	p.scheduleWatchLocked(gen, wait)
	p.mu.Unlock()
}

// notePageReady records the page's ready handshake and the server boot id it
// rendered against. The retry state resets: the current document is healthy.
func (p *panel) notePageReady(boot string) {
	p.mu.Lock()
	p.watch.ready()
	p.watchGen++
	p.stopWatchLocked()
	if boot != "" {
		p.pageBoot = boot
	}
	p.mu.Unlock()
	p.app.logf("panel: página lista")
	p.notifyPageVisibility(p.visibleNow())
}

// disarmLoadWatch stops waiting without a handshake: the panel is showing the
// local offline/unauthorized page, where no ready can arrive.
func (p *panel) disarmLoadWatch() {
	p.mu.Lock()
	p.watch.standby()
	p.watchGen++
	p.stopWatchLocked()
	p.mu.Unlock()
}

// loadPending reports whether the current /desk document still owes a ready.
func (p *panel) loadPending() bool {
	p.mu.Lock()
	defer p.mu.Unlock()
	return p.watch.waiting
}

// scheduleWatchLocked re-arms the single watchdog timer. The caller holds p.mu.
func (p *panel) scheduleWatchLocked(gen int, wait time.Duration) {
	p.stopWatchLocked()
	if wait <= 0 {
		wait = time.Millisecond
	}
	p.watchTimer = time.AfterFunc(wait, func() { p.watchTick(gen) })
}

// stopWatchLocked cancels the pending watchdog timer, if any. The caller holds
// p.mu.
func (p *panel) stopWatchLocked() {
	if p.watchTimer != nil {
		p.watchTimer.Stop()
		p.watchTimer = nil
	}
}

// watchTick fires when a navigation's ready window elapsed. It logs only the
// retry count and re-navigates while the server is online; a newer navigation
// or a ready invalidates the generation, so a stale tick does nothing.
func (p *panel) watchTick(gen int) {
	p.mu.Lock()
	if gen != p.watchGen || !p.watch.waiting {
		p.mu.Unlock()
		return
	}
	if !p.watch.expired(p.app.getStatus() == serverOnline) {
		// The server went offline mid-wait: no retry now, but keep watching so
		// the load resumes once it is back.
		p.watchGen++
		p.scheduleWatchLocked(p.watchGen, panelReadyWait)
		p.mu.Unlock()
		return
	}
	wait := p.watch.navigated()
	attempt := p.watch.attempt
	p.watchGen++
	next := p.watchGen
	p.scheduleWatchLocked(next, wait)
	p.mu.Unlock()
	if !p.active() {
		return
	}
	p.app.logf("panel: sin respuesta de la página, reintento n=%d", attempt)
	p.reloadDesk()
}

// reloadDesk replaces the document of the already-loaded panel. The window
// keeps its visibility and position; only the page reloads.
func (p *panel) reloadDesk() {
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	url := deskNavigationURL(p.app.cfg.DeskURL, p.app.token())
	p.app.logf("panel: cargando %s", redactURL(url))
	p.mu.Lock()
	p.desired = "desk"
	p.mu.Unlock()
	w.Dispatch(func() { w.Navigate(url) })
}

// openTurn navigates the already-open panel to the desk page with the finished
// turn id in the fragment. The page focuses that turn after it loads; the id is
// never sent to the server as a query parameter.
func (p *panel) openTurn(turnID string) {
	if !validTurnID(turnID) {
		return
	}
	p.mu.Lock()
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	url := deskNavigationURLForTurn(p.app.cfg.DeskURL, p.app.token(), turnID)
	p.app.logf("panel: abriendo turno terminado")
	p.mu.Lock()
	p.desired = "desk"
	p.mu.Unlock()
	w.Dispatch(func() { w.Navigate(url) })
	p.armLoadWatch()
}

// onServerBoot compares a desk stream snapshot's boot id with the one the
// loaded page reported. A different id means the page kept the previous
// process's JS: the shell reloads it. The same id (a brief reconnect) never
// reloads the chat.
func (p *panel) onServerBoot(boot string) {
	if boot == "" || !p.active() {
		return
	}
	p.mu.Lock()
	reported := p.pageBoot
	desired := p.desired
	reload := desired == "desk" && panelBootChanged(reported, boot)
	if reload {
		// Await the new document's handshake; a repeated snapshot must not
		// trigger a second reload.
		p.pageBoot = ""
	}
	p.mu.Unlock()
	if !reload {
		return
	}
	p.app.logf("panel: servidor reiniciado, recargando")
	p.syncContent(serverOnline, true)
}

// syncContent navigates to /desk when the server is reachable, or to the local
// friendly page when it is not. force re-navigates even when the desired page
// did not change.
func (p *panel) syncContent(status serverState, force bool) {
	next := "desk"
	switch status {
	case serverOffline:
		next = "offline"
	case serverUnauthorized:
		next = "unauthorized"
	}
	p.mu.Lock()
	current := p.desired
	w := p.webview
	p.mu.Unlock()
	if w == nil {
		return
	}
	if !force && current == next {
		return
	}
	switch next {
	case "desk":
		url := deskNavigationURL(p.app.cfg.DeskURL, p.app.token())
		p.app.logf("panel: cargando %s", redactURL(url))
		p.mu.Lock()
		p.desired = next
		p.mu.Unlock()
		w.Dispatch(func() { w.Navigate(url) })
		p.armLoadWatch()
	default:
		html := offlineHTML(next, p.app.cfg.Port)
		p.app.logf("panel: estado %s", next)
		p.mu.Lock()
		p.desired = next
		p.mu.Unlock()
		w.Dispatch(func() { w.SetHtml(html) })
		p.disarmLoadWatch()
	}
}

// onServerStatus keeps the panel in step with reachability. Online preloads the
// desk page even while hidden so the first open is instant.
func (p *panel) onServerStatus(prev, s serverState) {
	if !p.active() {
		return
	}
	if s == serverOnline {
		p.mu.Lock()
		visible, desired := p.visible, p.desired
		p.mu.Unlock()
		if visible || desired == "" || desired == "offline" || desired == "unauthorized" {
			// force=false: an already-loaded /desk is left alone, so a brief
			// stream reconnect never reloads the chat.
			p.syncContent(serverOnline, false)
		}
		return
	}
	if p.visibleNow() {
		p.syncContent(s, false)
	}
}

// panelInitScript runs before the desk page's own scripts on every document.
// It exposes the token to the page and, as a safety net for pages that call the
// API with fetch() but do not attach the header themselves, adds the bearer
// header to same-origin requests. It also wires the frameless title bar and
// native maximize: the shell's WebView2 binding does not expose Settings9
// (native -webkit-app-region support), so the page's postMessage control
// messages and its CSS drag region are forwarded to one bound Go function
// instead. The fragment navigation carries the token as well, matching the
// existing /terminal page contract.
func panelInitScript(token string) string {
	quoted := strconv.Quote(token)
	return `(function () {
  var markInShell = function () {
    try { document.documentElement.classList.add("in-shell"); } catch (e) {}
  };
  markInShell();
  try { document.addEventListener("DOMContentLoaded", markInShell); } catch (e) {}
  try {
    var sendPanel = function (kind) {
      try {
        if (typeof window.idupiPanelMessage === "function") {
          window.idupiPanelMessage(JSON.stringify({ type: kind }));
        }
      } catch (e) {}
    };
    var controlKind = function (value) {
      if (!value || typeof value !== "object") return "";
      return value.type === "hide" || value.type === "show" || value.type === "drag" || value.type === "maximize" ||
        value.type === "dictate_start" || value.type === "dictate_stop" ? value.type : "";
    };
    var patchHost = function () {
      try {
        var wv = window.chrome && window.chrome.webview;
        if (!wv || typeof wv.postMessage !== "function") return false;
        if (wv.__idupiPanelPatched) return true;
        var original = wv.postMessage.bind(wv);
        var control = function (message) {
          try {
            if (typeof message === "string") {
              var parsed = null;
              try { parsed = JSON.parse(message); } catch (e) { parsed = null; }
              if (parsed && typeof parsed === "object" && typeof parsed.type === "string") {
                var kind = controlKind(parsed);
                if (kind) sendPanel(kind);
                return;
              }
              return original(message);
            }
            var direct = controlKind(message);
            if (direct) sendPanel(direct);
          } catch (e) {}
        };
        try {
          wv.postMessage = control;
        } catch (e) {}
        if (wv.postMessage !== control) {
          try {
            Object.defineProperty(wv, "postMessage", { configurable: true, writable: true, value: control });
          } catch (e) {}
        }
        if (wv.postMessage !== control) return false;
        wv.__idupiPanelPatched = true;
        return true;
      } catch (e) { return false; }
    };
    if (!patchHost()) {
      try { document.addEventListener("DOMContentLoaded", patchHost); } catch (e) {}
      try { window.addEventListener("load", patchHost); } catch (e) {}
    }
    try {
      document.addEventListener("mousedown", function (event) {
        try {
          if (event.button !== 0) return;
          var node = event.target;
          for (var depth = 0; node && depth < 6; depth++, node = node.parentElement) {
            var style = getComputedStyle(node);
            var region = style.getPropertyValue("-webkit-app-region") || style.webkitAppRegion;
            if (region === "no-drag") return;
            if (region === "drag") { sendPanel("drag"); return; }
          }
        } catch (e) {}
      }, true);
    } catch (e) {}
  } catch (e) {}
  try {
    window.__IDUPI_DESK_TOKEN__ = ` + quoted + `;
    var token = window.__IDUPI_DESK_TOKEN__;
    if (!token || !window.fetch) return;
    var original = window.fetch.bind(window);
    window.fetch = function (input, init) {
      init = init || {};
      var rawURL = typeof input === "string" ? input : (input && input.url) || "";
      var sameOrigin = rawURL.indexOf("/") === 0 || rawURL.indexOf(location.origin) === 0;
      if (sameOrigin) {
        try {
          var headers = new Headers(init.headers || (typeof input !== "string" && input.headers) || {});
          if (!headers.has("Authorization")) headers.set("Authorization", "Bearer " + token);
          init.headers = headers;
        } catch (e) {}
      }
      return original(input, init);
    };
  } catch (e) {}
})();`
}
