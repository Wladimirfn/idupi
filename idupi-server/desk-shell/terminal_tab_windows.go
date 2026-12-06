//go:build windows

package main

import (
	"fmt"
	"math"
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"
)

// The terminal bookmark is a separate layered tool window because its outer
// pixels live outside the WebView panel. It never activates, follows the panel
// rect through one synchronization path, and renders only on its own window
// thread. Geometry and pixels are pure Go in terminal_geometry.go and
// terminal_render.go.

const (
	terminalTabClass       = "IDUPIDeskTerminalTab"
	msgTerminalTabRedraw   = wmApp + 13
	terminalTabTimerID     = 2
	terminalTabPulseMillis = 50
	terminalTabPulsePeriod = 2400

	wmMouseActivate = 0x0021
	maNoActivate    = 3
)

var activeTerminalTab *terminalTab

type terminalTab struct {
	app  *app
	hwnd atomic.Uintptr

	mu       sync.Mutex
	rect     rect
	visible  bool
	state    terminalState
	accent   rgba
	onRight  bool
	owner    uintptr     // the panel window that owns this bookmark (0 = none yet)
	surface  cellSurface // cached DIB; window thread only
	ulwError bool        // window thread only
}

func (a *app) createTerminalTab() error {
	t := &terminalTab{app: a, accent: colIndigo}
	a.terminalTab = t
	activeTerminalTab = t

	hinst, _, _ := procGetModuleHandleW.Call(0)
	cursor, _, _ := procLoadCursorW.Call(0, idcArrow)
	className := utf16Ptr(terminalTabClass)
	wc := wndClassEx{
		CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		Style:         csHRedraw | csVRedraw,
		LpfnWndProc:   syscall.NewCallback(terminalTabWndProc),
		HInstance:     hinst,
		HCursor:       cursor,
		LpszClassName: className,
	}
	if r, _, callErr := procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		a.logf("terminal-tab: RegisterClassExW falló (%v)", callErr)
	}
	exStyle := terminalTabExStyle()
	hwnd, _, err := procCreateWindowExW.Call(
		exStyle,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI Desk terminals"))),
		uintptr(wsPopup),
		0, 0, 1, 1,
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		a.terminalTab = nil
		activeTerminalTab = nil
		return fmt.Errorf("CreateWindowExW devolvió 0 (%v)", err)
	}
	t.hwnd.Store(hwnd)
	a.logf("terminal-tab: lista")
	// The panel runs on its own STA thread and may already be visible if the
	// owner opened it during startup; attach immediately instead of waiting for
	// the next move or stream event.
	a.syncTerminalTab()
	return nil
}

// sync is the only tab placement/visibility entry point. The panel calls it on
// show/hide, WM_WINDOWPOSCHANGED, drawer/maximize changes, stream/theme updates
// and cell-division completion. A busy cell always forces the tab hidden.
func (t *terminalTab) sync(panel rect, panelOnRight bool, work rect, dpi uint32, state terminalState, accent rgba, visible bool) {
	tabRect, _ := terminalTabRect(panel, panelOnRight, work, dpi)
	visible = visible && panel.valid() && t.hwnd.Load() != 0 && !t.app.cellBusy()
	t.mu.Lock()
	t.rect = tabRect
	t.visible = visible
	t.state = state
	t.accent = accent
	t.onRight = panelOnRight
	t.mu.Unlock()

	hwnd := t.hwnd.Load()
	if hwnd == 0 {
		return
	}
	if !visible {
		procKillTimer.Call(hwnd, terminalTabTimerID)
		showWindow(hwnd, swHide)
		return
	}
	// The bookmark is an owned window of the panel, so it shares the panel's
	// z-order and disappears with it, instead of floating over every app as a
	// topmost tool window.
	if panelHWND := t.app.panelHandle(); panelHWND != 0 {
		t.attachOwner(panelHWND)
	}
	setWindowPos(hwnd, 0, tabRect, terminalTabShowFlags())
	if state == terminalStateWorking {
		procSetTimer.Call(hwnd, terminalTabTimerID, terminalTabPulseMillis, 0)
	} else {
		procKillTimer.Call(hwnd, terminalTabTimerID)
	}
	procPostMessageW.Call(hwnd, msgTerminalTabRedraw, 0, 0)
}

// terminalTabExStyle is the bookmark's extended style: layered glass, no
// taskbar/Alt-Tab entry, never activates, and deliberately NOT WS_EX_TOPMOST.
// Its owner relationship, not a topmost band, is what keeps it with the panel.
func terminalTabExStyle() uintptr {
	return wsExLayered | wsExToolWindow | wsExNoActivate
}

// terminalTabShowFlags keeps the tab where the owner relationship placed it:
// reveal it without taking the top of the z-order band.
func terminalTabShowFlags() uint32 {
	return swpNoZOrder | swpNoActivate | swpShowWindow
}

// attachOwner makes the panel the bookmark's owner the first time the panel
// exists (it is created before WebView2 is ready). The tab is placed directly
// above that owner once; later placements keep SWP_NOZORDER so the tab follows
// the panel in z-order instead of jumping above other applications.
func (t *terminalTab) attachOwner(owner uintptr) {
	hwnd := t.hwnd.Load()
	if hwnd == 0 || owner == 0 {
		return
	}
	t.mu.Lock()
	changed := t.owner != owner
	if changed {
		t.owner = owner
	}
	r := t.rect
	t.mu.Unlock()
	if !changed {
		return
	}
	procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlpOwner), owner)
	// insertAfter = the owner: the tab lands directly above the panel, not at
	// the top of the whole z-order band.
	setWindowPos(hwnd, owner, r, swpNoMove|swpNoSize|swpNoActivate)
}

// panelHandle is the panel's window handle, or 0 while it is not ready.
func (a *app) panelHandle() uintptr {
	if a.panel == nil {
		return 0
	}
	return a.panel.handle()
}

func (t *terminalTab) hide() {
	t.mu.Lock()
	t.visible = false
	t.mu.Unlock()
	if hwnd := t.hwnd.Load(); hwnd != 0 {
		procKillTimer.Call(hwnd, terminalTabTimerID)
		showWindow(hwnd, swHide)
	}
}

// draw runs on the tab window thread and always passes a non-NULL pptSrc; this
// Win11 build otherwise reports success without compositing any pixels.
func (t *terminalTab) draw() {
	hwnd := t.hwnd.Load()
	if hwnd == 0 {
		return
	}
	t.mu.Lock()
	r, visible := t.rect, t.visible
	state, accent, onRight := t.state, t.accent, t.onRight
	t.mu.Unlock()
	if !visible || r.W < 1 || r.H < 1 {
		return
	}
	phase := float64(time.Now().UnixMilli()%terminalTabPulsePeriod) / terminalTabPulsePeriod * 2 * math.Pi
	frame := renderTerminalTab(int(r.W), int(r.H), terminalTabOptions{
		State: state, Accent: accent, PanelOnBubbleRight: onRight, PulsePhase: phase,
	})
	if len(frame) != int(r.W*r.H)*4 {
		return
	}

	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return
	}
	defer procReleaseDC.Call(0, hdcScreen)
	if !t.surface.ensure(hdcScreen, int(r.W), int(r.H)) {
		return
	}
	copyToPtr(t.surface.bits, frame)
	ptDst := point32{X: r.X, Y: r.Y}
	sz := size32{CX: r.W, CY: r.H}
	ptSrc := point32{X: 0, Y: 0}
	blend := blendFunction{BlendOp: acSrcOver, SourceConstantAlpha: 255, AlphaFormat: acSrcAlpha}
	ret, _, callErr := procUpdateLayeredWindow.Call(
		hwnd, hdcScreen,
		uintptr(unsafe.Pointer(&ptDst)), uintptr(unsafe.Pointer(&sz)),
		t.surface.hdcMem, uintptr(unsafe.Pointer(&ptSrc)), 0,
		uintptr(unsafe.Pointer(&blend)), ulwAlpha,
	)
	if ret == 0 && !t.ulwError {
		t.ulwError = true
		t.app.logf("terminal-tab: UpdateLayeredWindow falló (%v)", callErr)
	}
}

func terminalTabWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	t := activeTerminalTab
	if t == nil {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	switch msg {
	case wmPaint:
		return 0
	case msgTerminalTabRedraw:
		t.draw()
		return 0
	case wmTimer:
		if wp == terminalTabTimerID {
			t.draw()
		}
		return 0
	case wmLButtonUp:
		if t.app.panel != nil && !t.app.cellBusy() {
			t.app.panel.toggleDrawer()
		}
		return 0
	case wmMouseActivate:
		return maNoActivate
	case wmNCHitTest:
		return htClient
	case wmDestroy:
		procKillTimer.Call(hwnd, terminalTabTimerID)
		t.surface.release()
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

// syncTerminalTab reads a fresh panel rect, so native drags and resizes cannot
// leave a cached tab position behind. Visibility is gated by both panel.visible
// and the cell runner's busy latch.
func (a *app) syncTerminalTab() {
	t := a.terminalTab
	if t == nil {
		return
	}
	p := a.panel
	if p == nil {
		t.hide()
		return
	}
	hwnd := p.handle()
	visible := p.visibleNow() && hwnd != 0 && !a.cellBusy()
	panelRect := windowRectOf(hwnd)
	if !panelRect.valid() {
		visible = false
	}
	dpi := uint32(96)
	work := primaryWorkArea()
	if hwnd != 0 {
		dpi = getDpiForWindow(hwnd)
	}
	if panelRect.valid() {
		work = workAreaFor(point32{X: panelRect.X + panelRect.W/2, Y: panelRect.Y + panelRect.H/2})
		if work.W <= 0 || work.H <= 0 {
			work = primaryWorkArea()
		}
	}
	onRight := a.panelOnBubbleRight(panelRect)

	a.uiMu.Lock()
	summary := summarizeTerminals(a.terminals, time.Now())
	accent := a.accent
	a.uiMu.Unlock()
	t.sync(panelRect, onRight, work, dpi, summary.State, accent, visible)
}

func (a *app) destroyTerminalTab() {
	t := a.terminalTab
	if t == nil {
		return
	}
	t.hide()
	if hwnd := t.hwnd.Swap(0); hwnd != 0 {
		procDestroyWindow.Call(hwnd)
	}
	activeTerminalTab = nil
	a.terminalTab = nil
}
