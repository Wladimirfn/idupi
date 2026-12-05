//go:build windows

package main

import (
	"encoding/json"
	"strings"
	"unsafe"
)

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
)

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

// framelessPanelStyle is a popup with a sizing frame: no caption, no menu, no
// visible border, still resizable. DWM hangs the rounded corners and the
// backdrop on that frame. The frame's non-client area is removed separately in
// WM_NCCALCSIZE; only its resize semantics survive, restored by WM_NCHITTEST.
func framelessPanelStyle() uintptr {
	return wsPopup | wsThickFrame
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
// channel. Anything else is ignored by design.
type panelMessage int

const (
	panelMessageNone panelMessage = iota
	panelMessageHide
	panelMessageDrag
)

// parsePanelMessage accepts exactly {"type":"hide"} and {"type":"drag"} (JSON
// objects, whitespace tolerated). Unknown types, non-objects, malformed JSON
// and oversized payloads are ignored.
func parsePanelMessage(raw string) panelMessage {
	raw = strings.TrimSpace(raw)
	if raw == "" || len(raw) > 512 {
		return panelMessageNone
	}
	var msg struct {
		Type string `json:"type"`
	}
	if err := json.Unmarshal([]byte(raw), &msg); err != nil {
		return panelMessageNone
	}
	switch msg.Type {
	case "hide":
		return panelMessageHide
	case "drag":
		return panelMessageDrag
	default:
		return panelMessageNone
	}
}

// panelChromeOutcome records which best-effort DWM calls succeeded.
type panelChromeOutcome struct {
	Dark     bool
	Corners  bool
	Backdrop bool
	Frame    bool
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

// applyPanelChrome turns the plan into DWM calls. Every call is best-effort:
// an unsupported attribute simply leaves its outcome false and the window
// keeps working as a plain frameless panel.
func applyPanelChrome(hwnd uintptr, build uint32, plan panelChromePlan) panelChromeOutcome {
	var out panelChromeOutcome
	if hwnd == 0 {
		return out
	}
	// The DWM backdrop only shows where the window itself paints nothing
	// opaque. Clearing the class brush keeps every DWM-managed pixel as glass.
	clearClassBackground(hwnd)
	// Dark mode must be in place BEFORE the backdrop is requested. If DWM is
	// still in its light variant when the acrylic is composed it renders the
	// greyish frame the owner saw; there is no separate "dark acrylic" enum,
	// the immersive dark-mode attribute is the dark variant.
	if plan.DarkMode {
		attr := darkModeAttribute(build)
		out.Dark = dwmSetWindowInt(hwnd, attr, 1)
		if !out.Dark && attr != dwmwaUseImmersiveDarkModeOld {
			out.Dark = dwmSetWindowInt(hwnd, dwmwaUseImmersiveDarkModeOld, 1)
		}
	}
	if plan.ExtendFrame {
		out.Frame = dwmExtendFrame(hwnd)
	}
	if plan.Rounded {
		out.Corners = dwmSetWindowInt(hwnd, dwmwaWindowCornerPreference, dwmcpRound)
	}
	if plan.Backdrop {
		// DWMSBT_TRANSIENTWINDOW is the acrylic backdrop; composed after dark
		// mode it is the dark acrylic.
		out.Backdrop = dwmSetWindowInt(hwnd, dwmwaSystemBackdropType, dwmsbtTransientWindow)
	}
	return out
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
