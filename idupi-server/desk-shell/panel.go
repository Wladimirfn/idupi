//go:build windows

package main

import (
	"runtime"
	"strconv"
	"strings"
	"sync"
	"syscall"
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

	mu       sync.Mutex
	webview  webview2.WebView
	hwnd     uintptr
	prevProc uintptr
	visible  bool
	desired  string // "", "desk", "offline", "unauthorized"
	running  bool
	failure  string

	ready     chan struct{}
	readyOnce sync.Once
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
			Title:  "IDUPI Desk",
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

	p.installChrome(hwnd)
	_ = w.Bind("idupiRetry", func() {
		p.app.logf("panel: reintento manual")
		p.app.wakeProbe()
	})
	w.Init(panelInitScript(p.app.token()))
	showWindow(hwnd, swHide)
	p.app.logf("panel: listo")

	// If the probe already finished before WebView2 was ready, catch up now.
	if status := p.app.getStatus(); status != serverUnknown {
		p.syncContent(status, true)
	}

	w.Run()

	p.mu.Lock()
	p.hwnd = 0
	p.running = false
	p.webview = nil
	p.mu.Unlock()
}

// installChrome gives the panel a tool-window identity (no taskbar/Alt-Tab
// entry), its icon, a minimum size, the persisted geometry and the close-hide
// subclass.
func (p *panel) installChrome(hwnd uintptr) {
	exStyle, _, _ := procGetWindowLongPtrW.Call(hwnd, winLongIndex(gwlExStyle))
	procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlExStyle), exStyle|wsExToolWindow)
	procSetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(utf16Ptr("IDUPI Desk"))))

	iconSize := int(metric(smCxSmIcon))
	if iconSize <= 0 {
		iconSize = 16
	}
	icon := createMessageIcon(iconSize, renderIcon(iconSize))
	if icon != 0 {
		procSendMessageW.Call(hwnd, wmSetIcon, iconBig, icon)
		procSendMessageW.Call(hwnd, wmSetIcon, iconSmall, icon)
	}

	prev, _, _ := procSetWindowLongPtrW.Call(hwnd, winLongIndex(gwlpWndProc), syscall.NewCallback(panelWndProc))
	p.prevProc = prev

	r := p.app.stateSnapshot().Panel
	work := workAreaFor(point32{X: r.X + r.W/2, Y: r.Y + r.H/2})
	if work.W > 0 {
		r = clampRect(r, work)
	}
	setWindowPos(hwnd, 0, r, swpNoZOrder|swpNoActivate|swpFrameChanged)
}

func panelWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	p := activePanel
	if p == nil || p.prevProc == 0 {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	switch msg {
	case wmClose:
		// The close button hides the panel instead of destroying the WebView,
		// so reopening is instant. On quit the flag lets the real close through.
		if !p.app.quitting.Load() {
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
			X: scaleFor(dpi, 380),
			Y: scaleFor(dpi, 520),
		}
		copyToPtr(lp, unsafeBytes(&mmi))
		return 0
	case wmExitSizeMove:
		p.app.persistPanelRect(hwnd)
	}
	r, _, _ := procCallWindowProcW.Call(p.prevProc, hwnd, msg, wp, lp)
	return r
}

// show reveals the panel and makes sure it is showing the right document.
func (p *panel) show() {
	status := p.app.getStatus()
	p.syncContent(status, false)
	p.mu.Lock()
	hwnd := p.hwnd
	p.visible = true
	p.mu.Unlock()
	if hwnd == 0 {
		return
	}
	showWindow(hwnd, swShowNormal)
	procSetForegroundWindow.Call(hwnd)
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
	r := p.app.stateSnapshot().Panel
	work := workAreaFor(point32{X: r.X + r.W/2, Y: r.Y + r.H/2})
	if work.W <= 0 {
		return
	}
	r = clampRect(r, work)
	if visible {
		setWindowPos(hwnd, 0, r, swpNoZOrder|swpNoActivate)
	}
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
	default:
		html := offlineHTML(next, p.app.cfg.Port)
		p.app.logf("panel: estado %s", next)
		p.mu.Lock()
		p.desired = next
		p.mu.Unlock()
		w.Dispatch(func() { w.SetHtml(html) })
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
// header to same-origin requests. The fragment navigation carries the token as
// well, matching the existing /terminal page contract.
func panelInitScript(token string) string {
	quoted := strconv.Quote(token)
	return `(function () {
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
