//go:build windows

package main

import (
	"encoding/json"
	"path/filepath"
	"strings"
	"unsafe"
)

// panelCapturePathMax bounds the frozen-capture path the page may hand the
// native overlay; the whole panel message is already capped at 512 bytes.
const panelCapturePathMax = 400

// panel_glass.go owns the "glass panel" half of the WebView2 window: the
// frameless style, the DWM attributes (rounded corners, dark titlebar, acrylic
// backdrop) and the tiny web-message protocol the page uses for its custom
// title bar. The decisions are pure functions so they can be unit-tested; the
// Win32/DWM calls are best-effort and only their outcome kinds are logged.

const (
	// WebView2 reads WEBVIEW2_DEFAULT_BACKGROUND_COLOR once, when the
	// controller is created. Alpha is the first byte, so "00000000" is fully
	// transparent and "FF..." is opaque. The high-level go-webview2 binding
	// does not expose ICoreWebView2Controller2.put_DefaultBackgroundColor, so
	// this documented environment variable is the supported route.
	webviewBackgroundEnv         = "WEBVIEW2_DEFAULT_BACKGROUND_COLOR"
	webviewBackgroundTransparent = "00000000"
	webviewBackgroundDark        = "FF12141A"

	dwmBackdropBuild     = 22621 // Windows 11 22H2: DWMWA_SYSTEMBACKDROP_TYPE
	dwmRoundedBuild      = 22000 // Windows 11 21H2: DWMWA_WINDOW_CORNER_PREFERENCE
	dwmDarkModeBuild     = 17763 // Windows 10 1809: immersive dark mode
	dwmDarkModeAttrBuild = 19041 // Windows 10 20H1 moved the dark-mode attribute from 19 to 20
	dwmColorBuild        = 22000 // Windows 11: DWMWA_BORDER_COLOR / DWMWA_CAPTION_COLOR
)

// panelBorderColor is a subtle dark indigo for DWMWA_BORDER_COLOR, expressed
// as a COLORREF (0x00BBGGRR): RGB(45, 50, 90) = #2D325A.
const panelBorderColor int32 = 0x005A322D

// panelBackdrop selects the DWM system backdrop material used on Windows 11
// 22H2+. Mica (DWMSBT_MAINWINDOW) follows the window's immersive dark mode
// reliably, so it is the default; acrylic (DWMSBT_TRANSIENTWINDOW) stays
// available behind the -backdrop switch.
type panelBackdrop int

const (
	panelBackdropMica panelBackdrop = iota
	panelBackdropAcrylic
)

func (b panelBackdrop) String() string {
	if b == panelBackdropAcrylic {
		return "acrylic"
	}
	return "mica"
}

// panelBackdropType maps the preference to its DWMSBT_* value.
func panelBackdropType(pref panelBackdrop) int32 {
	if pref == panelBackdropAcrylic {
		return dwmsbtTransientWindow
	}
	return dwmsbtMainWindow
}

// panelChromePlan is the target look for one OS build. Transparent backgrounds
// only make sense where DWM can extend the frame, so Windows 10 keeps an opaque
// dark WebView background and the panel degrades to a plain frameless window.
type panelChromePlan struct {
	Background  string
	DarkMode    bool
	Rounded     bool
	Backdrop    bool
	ExtendFrame bool
}

func planPanelChrome(build uint32) panelChromePlan {
	switch {
	case build >= dwmBackdropBuild:
		return panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			Backdrop:    true,
			ExtendFrame: true,
		}
	case build >= dwmRoundedBuild:
		return panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			ExtendFrame: true,
		}
	case build >= dwmDarkModeBuild:
		return panelChromePlan{Background: webviewBackgroundDark, DarkMode: true}
	default:
		return panelChromePlan{Background: webviewBackgroundDark}
	}
}

// darkModeAttribute picks the DWMWA_USE_IMMERSIVE_DARK_MODE value the running
// build understands. Anything older than 20H1 only knows 19.
func darkModeAttribute(build uint32) uintptr {
	if build >= dwmDarkModeAttrBuild {
		return dwmwaUseImmersiveDarkMode
	}
	return dwmwaUseImmersiveDarkModeOld
}

// panelWindowStyle replaces whatever style the host window was created with
// (go-webview2 creates it as WS_OVERLAPPEDWINDOW) by the frameless panel style:
// WS_POPUP | WS_THICKFRAME plus only the visibility bit the window already
// carried. Caption, system-menu and dialog-frame bits never survive, so DWM has
// no caption of its own to paint. DWM still hangs the rounded corners and the
// backdrop on the sizing frame; its non-client area is removed in
// WM_NCCALCSIZE and only its resize semantics survive, restored by
// WM_NCHITTEST.
func panelWindowStyle(current uintptr) uintptr {
	return wsPopup | wsThickFrame | (current & wsVisible)
}

// uxtheme's non-client attribute vocabulary. WTA_NONCLIENT tells uxtheme not to
// draw a caption, an icon or a system menu for the window even though DWM
// extends the frame over the whole client area.
const (
	wtaNonClient = 1

	wtncaNoDrawCaption = 0x00000001
	wtncaNoDrawIcon    = 0x00000002
	wtncaNoSysMenu     = 0x00000004
)

// wtaOptions mirrors WTA_OPTIONS from uxtheme.h.
type wtaOptions struct {
	Flags uint32
	Mask  uint32
}

// panelNonClientThemeOptions is the SetWindowThemeAttribute plan: suppress the
// native caption, icon and system menu, with the same bits in Flags and Mask.
func panelNonClientThemeOptions() wtaOptions {
	flags := uint32(wtncaNoDrawCaption | wtncaNoDrawIcon | wtncaNoSysMenu)
	return wtaOptions{Flags: flags, Mask: flags}
}

// panelEdgeLogical is the width of the invisible resize band, in 96-DPI
// logical pixels. It is scaled to the window's DPI at hit-test time.
const panelEdgeLogical int32 = 6

func panelResizeEdge(dpi uint32) int32 {
	return scaleFor(dpi, panelEdgeLogical)
}

// panelRemovesNonClient reports whether WM_NCCALCSIZE must drop the entire
// non-client area. wParam TRUE means the system is asking for the new client
// area; returning 0 leaves it equal to the window, removing the strip and
// border band. wParam FALSE keeps the default calculation.
func panelRemovesNonClient(wp uintptr) bool {
	return wp != 0
}

// panelHitTest classifies a client-local point against the resize band. It
// returns one of the HT* resize codes inside the band and htClient elsewhere so
// the page keeps receiving normal mouse input (its drag region still goes
// through the existing drag message).
func panelHitTest(x, y, width, height, edge int32) uintptr {
	if width <= 0 || height <= 0 || edge <= 0 {
		return htClient
	}
	if x < 0 || y < 0 || x >= width || y >= height {
		return htClient
	}
	left := x < edge
	right := x >= width-edge
	top := y < edge
	bottom := y >= height-edge
	switch {
	case top && left:
		return htTopLeft
	case top && right:
		return htTopRight
	case bottom && left:
		return htBottomLeft
	case bottom && right:
		return htBottomRight
	case left:
		return htLeft
	case right:
		return htRight
	case top:
		return htTop
	case bottom:
		return htBottom
	default:
		return htClient
	}
}

// panelMessage is the only vocabulary the page may send over the host-message
// channel. Anything else is ignored by design. `ready` is the page's load
// handshake; older shells that do not know it simply ignore the message.
type panelMessage int

const (
	panelMessageNone panelMessage = iota
	panelMessageHide
	panelMessageShow
	panelMessageDictateStart
	panelMessageDictateStop
	panelMessageDictatePause
	panelMessageDictateResume
	panelMessageCaptureBegin
	panelMessageCaptureEnd
	panelMessageCaptureOverlay
	panelMessageDrag
	panelMessageMaximize
	panelMessageReady
)

// panelMessageDetails is one parsed host message: the kind plus the ready
// handshake's server boot id (empty for the title-bar vocabulary).
type panelMessageDetails struct {
	kind panelMessage
	boot string
	// path is the frozen capture the native overlay paints; it is empty for
	// every other message.
	path string
	// continuous asks the recognizer to stay open across finals (Live mode).
	continuous bool
}

// parsePanelMessage accepts the native title-bar vocabulary. Unknown types,
// non-objects, malformed JSON and oversized payloads are ignored.
func parsePanelMessage(raw string) panelMessage {
	return parsePanelMessageDetails(raw).kind
}

// parsePanelMessageDetails is the single parser behind parsePanelMessage; it
// also reads the `boot` field of the page's ready handshake. The boot id is
// trimmed and bounded, and a malformed one never fails the whole message.
func parsePanelMessageDetails(raw string) panelMessageDetails {
	raw = strings.TrimSpace(raw)
	if raw == "" || len(raw) > 512 {
		return panelMessageDetails{}
	}
	var msg struct {
		Type       string `json:"type"`
		Boot       string `json:"boot"`
		Path       string `json:"path"`
		Continuous bool   `json:"continuous"`
	}
	if err := json.Unmarshal([]byte(raw), &msg); err != nil {
		return panelMessageDetails{}
	}
	switch msg.Type {
	case "ready":
		boot := strings.TrimSpace(msg.Boot)
		if len(boot) > panelBootMaxLen {
			boot = ""
		}
		return panelMessageDetails{kind: panelMessageReady, boot: boot}
	case "hide":
		return panelMessageDetails{kind: panelMessageHide}
	case "show":
		return panelMessageDetails{kind: panelMessageShow}
	case "dictate_start":
		return panelMessageDetails{kind: panelMessageDictateStart, continuous: msg.Continuous}
	case "dictate_stop":
		return panelMessageDetails{kind: panelMessageDictateStop}
	case "dictate_pause":
		return panelMessageDetails{kind: panelMessageDictatePause}
	case "dictate_resume":
		return panelMessageDetails{kind: panelMessageDictateResume}
	case "capture_begin":
		return panelMessageDetails{kind: panelMessageCaptureBegin}
	case "capture_end":
		return panelMessageDetails{kind: panelMessageCaptureEnd}
	case "capture_overlay":
		path := strings.TrimSpace(msg.Path)
		if path == "" || len(path) > panelCapturePathMax || !filepath.IsAbs(path) ||
			!strings.HasSuffix(strings.ToLower(path), ".png") {
			return panelMessageDetails{}
		}
		return panelMessageDetails{kind: panelMessageCaptureOverlay, path: path}
	case "drag":
		return panelMessageDetails{kind: panelMessageDrag}
	case "maximize":
		return panelMessageDetails{kind: panelMessageMaximize}
	default:
		return panelMessageDetails{}
	}
}

// panelChromeOutcome records which best-effort DWM/uxtheme calls succeeded.
type panelChromeOutcome struct {
	Dark     bool
	Theme    bool
	Corners  bool
	Backdrop bool
	Frame    bool
}

// panelDwmAttribute is one DwmSetWindowAttribute request in plan order.
type panelDwmAttribute struct {
	Attribute uintptr
	Value     int32
}

// panelDwmAttributes is the ordered attribute plan for the panel. Immersive
// dark mode comes first: the system backdrop and any caption/border color are
// composed from the window's dark variant, so it must already be in place.
// Rounded corners come next, then the backdrop material, then the caption and
// border colors. Only attributes the running build understands are named; every
// call stays best-effort, so an unsupported one simply has no effect.
func panelDwmAttributes(build uint32, dark, rounded, backdrop bool, pref panelBackdrop) []panelDwmAttribute {
	var attrs []panelDwmAttribute
	if dark {
		attrs = append(attrs, panelDwmAttribute{Attribute: darkModeAttribute(build), Value: 1})
	}
	if rounded && build >= dwmRoundedBuild {
		attrs = append(attrs, panelDwmAttribute{Attribute: dwmwaWindowCornerPreference, Value: dwmcpRound})
	}
	if backdrop && build >= dwmBackdropBuild {
		attrs = append(attrs, panelDwmAttribute{Attribute: dwmwaSystemBackdropType, Value: panelBackdropType(pref)})
	}
	if build >= dwmColorBuild {
		attrs = append(attrs,
			panelDwmAttribute{Attribute: dwmwaCaptionColor, Value: dwmwaColorNone},
			panelDwmAttribute{Attribute: dwmwaBorderColor, Value: panelBorderColor},
		)
	}
	return attrs
}

type dwmMargins struct {
	Left, Top, Right, Bottom int32
}

type osVersionInfoW struct {
	Size         uint32
	MajorVersion uint32
	MinorVersion uint32
	BuildNumber  uint32
	PlatformID   uint32
	CSDVersion   [128]uint16
}

// windowsBuildNumber reads the real build through ntdll (GetVersionEx lies for
// unmanifested processes).
func windowsBuildNumber() uint32 {
	var info osVersionInfoW
	info.Size = uint32(unsafe.Sizeof(info))
	if r, _, _ := procRtlGetVersion.Call(uintptr(unsafe.Pointer(&info))); r != 0 {
		return 0
	}
	return info.BuildNumber
}

// applyPanelChrome turns the plan into DWM/uxtheme calls. Every call is
// best-effort: an unsupported attribute simply leaves its outcome false and the
// window keeps working as a plain frameless panel.
func applyPanelChrome(hwnd uintptr, build uint32, pref panelBackdrop, plan panelChromePlan) panelChromeOutcome {
	var out panelChromeOutcome
	if hwnd == 0 {
		return out
	}
	// The DWM backdrop only shows where the window itself paints nothing
	// opaque. Clearing the class brush keeps every DWM-managed pixel as glass.
	clearClassBackground(hwnd)
	// uxtheme gets the first word: it stops DWM from painting the native
	// caption, icon and system menu over the extended frame.
	out.Theme = suppressPanelNonClient(hwnd)
	if plan.ExtendFrame {
		out.Frame = dwmExtendFrame(hwnd)
	}
	for _, attr := range panelDwmAttributes(build, plan.DarkMode, plan.Rounded, plan.Backdrop, pref) {
		switch attr.Attribute {
		case dwmwaUseImmersiveDarkMode, dwmwaUseImmersiveDarkModeOld:
			// Fall back to the pre-20H1 attribute number when the running
			// build rejects the current one.
			out.Dark = applyPanelDarkMode(hwnd, build)
		case dwmwaWindowCornerPreference:
			out.Corners = dwmSetWindowInt(hwnd, attr.Attribute, attr.Value) || out.Corners
		case dwmwaSystemBackdropType:
			out.Backdrop = dwmSetWindowInt(hwnd, attr.Attribute, attr.Value) || out.Backdrop
		default:
			dwmSetWindowInt(hwnd, attr.Attribute, attr.Value)
		}
	}
	return out
}

// applyPanelDarkMode asks for the immersive dark variant of the window, which
// tints the system backdrop and any residual caption/border. It must run before
// the backdrop is requested, both on the first show and whenever it is
// re-applied. Best effort: some builds only know the old attribute number.
func applyPanelDarkMode(hwnd uintptr, build uint32) bool {
	attr := darkModeAttribute(build)
	if dwmSetWindowInt(hwnd, attr, 1) {
		return true
	}
	if attr != dwmwaUseImmersiveDarkModeOld {
		return dwmSetWindowInt(hwnd, dwmwaUseImmersiveDarkModeOld, 1)
	}
	return false
}

// suppressPanelNonClient calls SetWindowThemeAttribute(WTA_NONCLIENT) so
// uxtheme draws no caption, icon or system menu for the panel. Success is any
// non-negative HRESULT (S_OK is zero).
func suppressPanelNonClient(hwnd uintptr) bool {
	opts := panelNonClientThemeOptions()
	r, _, _ := procSetWindowThemeAttribute.Call(
		hwnd,
		wtaNonClient,
		uintptr(unsafe.Pointer(&opts)),
		unsafe.Sizeof(opts),
	)
	return int32(r) >= 0
}

func dwmSetWindowInt(hwnd, attr uintptr, value int32) bool {
	r, _, _ := procDwmSetWindowAttribute.Call(
		hwnd,
		attr,
		uintptr(unsafe.Pointer(&value)),
		unsafe.Sizeof(value),
	)
	return r == 0
}

func dwmExtendFrame(hwnd uintptr) bool {
	m := dwmMargins{Left: -1, Top: -1, Right: -1, Bottom: -1}
	r, _, _ := procDwmExtendFrameIntoClientArea.Call(hwnd, uintptr(unsafe.Pointer(&m)))
	return r == 0
}
