//go:build windows

package main

import (
	"sync"
	"syscall"
	"unsafe"
)

// Win32 bindings used by the bubble, the tray icon and the panel window. They
// are deliberately explicit (no CGO, no third-party wrapper) and mirrored after
// idupi-server/screen-helper, which uses the same style.

var (
	user32   = syscall.NewLazyDLL("user32.dll")
	gdi32    = syscall.NewLazyDLL("gdi32.dll")
	shcore   = syscall.NewLazyDLL("shcore.dll")
	kernel32 = syscall.NewLazyDLL("kernel32.dll")
	shell32  = syscall.NewLazyDLL("shell32.dll")
	dwmapi   = syscall.NewLazyDLL("dwmapi.dll")
	uxtheme  = syscall.NewLazyDLL("uxtheme.dll")
	ntdll    = syscall.NewLazyDLL("ntdll.dll")

	procRegisterClassExW    = user32.NewProc("RegisterClassExW")
	procCreateWindowExW     = user32.NewProc("CreateWindowExW")
	procDefWindowProcW      = user32.NewProc("DefWindowProcW")
	procCallWindowProcW     = user32.NewProc("CallWindowProcW")
	procDestroyWindow       = user32.NewProc("DestroyWindow")
	procShowWindow          = user32.NewProc("ShowWindow")
	procIsWindowVisible     = user32.NewProc("IsWindowVisible")
	procUpdateWindow        = user32.NewProc("UpdateWindow")
	procSetWindowPos        = user32.NewProc("SetWindowPos")
	procGetWindowRect       = user32.NewProc("GetWindowRect")
	procSetWindowLongPtrW   = user32.NewProc("SetWindowLongPtrW")
	procGetWindowLongPtrW   = user32.NewProc("GetWindowLongPtrW")
	procSetCapture          = user32.NewProc("SetCapture")
	procReleaseCapture      = user32.NewProc("ReleaseCapture")
	procGetCursorPos        = user32.NewProc("GetCursorPos")
	procSetForegroundWindow = user32.NewProc("SetForegroundWindow")
	procPostMessageW        = user32.NewProc("PostMessageW")
	procGetMessageW         = user32.NewProc("GetMessageW")
	procTranslateMessage    = user32.NewProc("TranslateMessage")
	procDispatchMessageW    = user32.NewProc("DispatchMessageW")
	procRegisterHotKey      = user32.NewProc("RegisterHotKey")
	procUnregisterHotKey    = user32.NewProc("UnregisterHotKey")
	procCreatePopupMenu     = user32.NewProc("CreatePopupMenu")
	procAppendMenuW         = user32.NewProc("AppendMenuW")
	procTrackPopupMenu      = user32.NewProc("TrackPopupMenu")
	procDestroyMenu         = user32.NewProc("DestroyMenu")
	procSetWindowTextW      = user32.NewProc("SetWindowTextW")
	procSendMessageW        = user32.NewProc("SendMessageW")
	procDragAcceptFiles     = shell32.NewProc("DragAcceptFiles")
	procDragQueryFileW      = shell32.NewProc("DragQueryFileW")
	procDragFinish          = shell32.NewProc("DragFinish")
	procGetDpiForWindow     = user32.NewProc("GetDpiForWindow")
	procGetDpiForSystem     = user32.NewProc("GetDpiForSystem")
	procSetProcessDpiCtx    = user32.NewProc("SetProcessDpiAwarenessContext")
	procSetProcessDPIAware  = user32.NewProc("SetProcessDPIAware")
	procMonitorFromPoint    = user32.NewProc("MonitorFromPoint")
	procEnumDisplayMonitors = user32.NewProc("EnumDisplayMonitors")
	procGetMonitorInfoW     = user32.NewProc("GetMonitorInfoW")
	procGetDpiForMonitor    = shcore.NewProc("GetDpiForMonitor")
	procGetSystemMetrics    = user32.NewProc("GetSystemMetrics")
	procLoadCursorW         = user32.NewProc("LoadCursorW")
	procUpdateLayeredWindow = user32.NewProc("UpdateLayeredWindow")
	procGetDC               = user32.NewProc("GetDC")
	procReleaseDC           = user32.NewProc("ReleaseDC")
	procTrackMouseEvent     = user32.NewProc("TrackMouseEvent")
	procSetTimer            = user32.NewProc("SetTimer")
	procKillTimer           = user32.NewProc("KillTimer")
	procCreateIconIndirect  = user32.NewProc("CreateIconIndirect")
	procDestroyIcon         = user32.NewProc("DestroyIcon")
	procMessageBoxW         = user32.NewProc("MessageBoxW")
	procGetForegroundWindow = user32.NewProc("GetForegroundWindow")
	procPostQuitMessage     = user32.NewProc("PostQuitMessage")
	procGetWindowLongPtrAlt = user32.NewProc("GetWindowLongW")
	procScreenToClient      = user32.NewProc("ScreenToClient")
	procGetClientRect       = user32.NewProc("GetClientRect")
	procGetWindow           = user32.NewProc("GetWindow")
	procSetClassLongPtrW    = user32.NewProc("SetClassLongPtrW")
	procRedrawWindow        = user32.NewProc("RedrawWindow")
	procFillRect            = user32.NewProc("FillRect")

	procCreateCompatibleDC = gdi32.NewProc("CreateCompatibleDC")
	procDeleteDC           = gdi32.NewProc("DeleteDC")
	procCreateDIBSection   = gdi32.NewProc("CreateDIBSection")
	procSelectObject       = gdi32.NewProc("SelectObject")
	procDeleteObject       = gdi32.NewProc("DeleteObject")
	procCreateBitmap       = gdi32.NewProc("CreateBitmap")
	procGetStockObject     = gdi32.NewProc("GetStockObject")

	procGetModuleHandleW  = kernel32.NewProc("GetModuleHandleW")
	procCreateMutexW      = kernel32.NewProc("CreateMutexW")
	procCreateEventW      = kernel32.NewProc("CreateEventW")
	procSetEvent          = kernel32.NewProc("SetEvent")
	procWaitForSingleObj  = kernel32.NewProc("WaitForSingleObject")
	procGetModuleFileName = kernel32.NewProc("GetModuleFileNameW")
	procGetConsoleWindow  = kernel32.NewProc("GetConsoleWindow")
	procGetConsolePids    = kernel32.NewProc("GetConsoleProcessList")
	procRtlMoveMemory     = kernel32.NewProc("RtlMoveMemory")

	procShellNotifyIconW = shell32.NewProc("Shell_NotifyIconW")

	procDwmSetWindowAttribute        = dwmapi.NewProc("DwmSetWindowAttribute")
	procDwmExtendFrameIntoClientArea = dwmapi.NewProc("DwmExtendFrameIntoClientArea")
	procSetWindowThemeAttribute      = uxtheme.NewProc("SetWindowThemeAttribute")
	procRtlGetVersion                = ntdll.NewProc("RtlGetVersion")
)

// Window messages and styles.
const (
	wmDestroy          = 0x0002
	wmClose            = 0x0010
	wmPaint            = 0x000F
	wmEraseBkgnd       = 0x0014
	wmSize             = 0x0005
	wmGetMinMaxInfo    = 0x0024
	wmWindowPosChanged = 0x0047
	wmMouseMove        = 0x0200
	wmLButtonDown      = 0x0201
	wmLButtonUp        = 0x0202
	wmLButtonDblClk    = 0x0203
	wmRButtonUp        = 0x0205
	wmMouseLeave       = 0x02A3
	wmTimer            = 0x0113
	wmDpiChanged       = 0x02E0
	wmDisplayChange    = 0x007E
	wmHotkey           = 0x0312
	wmExitSizeMove     = 0x0232
	wmSetIcon          = 0x0080
	wmDropFiles        = 0x0233
	wmContextMenu      = 0x007B
	wmNCCalcSize       = 0x0083
	wmNCHitTest        = 0x0084
	wmNCLButtonDown    = 0x00A1
	wmApp              = 0x8000 // jchv Dispatch uses WM_APP; our own messages start above it
	msgRedraw          = wmApp + 10
	msgAgentPointer    = wmApp + 12
	trayCallbackMsg    = wmApp + 11

	// Hit-test results returned from WM_NCHITTEST. htTransparent makes the
	// WebView2 child window step aside for the 6 px resize band so the panel
	// window underneath can answer with one of the resize codes.
	htCaption     = 2
	htClient      = 1
	htTransparent = ^uintptr(0)
	htLeft        = 10
	htRight       = 11
	htTop         = 12
	htTopLeft     = 13
	htTopRight    = 14
	htBottom      = 15
	htBottomLeft  = 16
	htBottomRight = 17

	iconSmall = 0
	iconBig   = 1

	wsPopup           = 0x80000000
	wsThickFrame      = 0x00040000
	wsCaption         = 0x00C00000
	wsSysMenu         = 0x00080000
	wsDlgFrame        = 0x00400000
	wsBorder          = 0x00800000
	wsMinimizeBox     = 0x00020000
	wsMaximizeBox     = 0x00010000
	wsOverlappedWndow = 0x00CF0000
	wsVisible         = 0x10000000

	wsExTopmost     = 0x00000008
	wsExTransparent = 0x00000020
	wsExToolWindow  = 0x00000080
	wsExLayered     = 0x00080000
	wsExNoActivate  = 0x08000000

	swHide       = 0
	swShow       = 5
	swShowNormal = 1
	swRestore    = 9

	swpNoSize       = 0x0001
	swpNoMove       = 0x0002
	swpNoZOrder     = 0x0004
	swpNoActivate   = 0x0010
	swpFrameChanged = 0x0020
	swpShowWindow   = 0x0040

	// RedrawWindow flags: invalidate the whole window (not just the newly
	// exposed band), erase it, and repaint the DWM frame.
	rdwInvalidate = 0x0001
	rdwErase      = 0x0004
	rdwFrame      = 0x0400

	// blackBrush is the GDI stock BLACK_BRUSH index. A black fill is the DWM
	// extended-frame glass key: it clears the preserved surface without
	// painting an opaque colour over Mica.
	blackBrush = 4

	gwlpWndProc       int32 = -4
	gwlpOwner         int32 = -8 // GWLP_HWNDPARENT: the owner of a top-level window
	gwlExStyle        int32 = -20
	gwlStyle          int32 = -16
	gwChild           int32 = 5
	gclpHbrBackground int32 = -10

	cwUseDefault = 0x80000000
	idcArrow     = 32512

	csHRedraw = 0x0002
	csVRedraw = 0x0001
	csDblClks = 0x0008

	smCxSmIcon = 49
	smCySmIcon = 50

	tmeLeave = 0x0002

	monitorDefaultToNearest = 2

	modNoRepeat = 0x4000

	tpmRightButton = 0x0002
	tpmNonotify    = 0x0080
	tpmReturnCmd   = 0x0100

	mfString    = 0x00000000
	mfPopup     = 0x00000010
	mfSeparator = 0x00000800
	mfGrayed    = 0x00000001
	mfDisabled  = 0x00000002

	nimAdd    = 0
	nimModify = 1
	nimDelete = 2
	nimSetVer = 4

	nifMessage          = 0x01
	nifIcon             = 0x02
	nifTip              = 0x04
	nifInfo             = 0x10
	nifShowTip          = 0x80
	niifInfo            = 0x01
	niifWarning         = 0x02
	niifError           = 0x03
	ninSelect           = 0x0400
	ninKeysel           = 0x0401
	ninBalloonUserClick = 0x0405
	notifyVersion4      = 4

	ulwAlpha      = 0x00000002
	acSrcOver     = 0x00
	acSrcAlpha    = 0x01
	dibRGBColors  = 0
	biRGB         = 0
	hWndTopMost   = ^uintptr(0) // (HWND)-1
	hWndNoTopMost = ^uintptr(1) // (HWND)-2

	errorAlreadyExists = 183

	mbOK        = 0x00000000
	mbIconError = 0x00000010
	mbIconInfo  = 0x00000040

	sizeMinimized = 1

	// DWM window attributes used for the glass panel, best-effort: older
	// Windows builds simply reject them and the panel stays a dark frameless
	// window.
	dwmwaUseImmersiveDarkMode    = 20
	dwmwaUseImmersiveDarkModeOld = 19
	dwmwaWindowCornerPreference  = 33
	dwmwaBorderColor             = 34
	dwmwaCaptionColor            = 35
	dwmwaSystemBackdropType      = 38

	dwmcpRound            = 2 // DWMWCP_ROUND
	dwmsbtMainWindow      = 2 // DWMSBT_MAINWINDOW (Mica)
	dwmsbtTransientWindow = 3 // DWMSBT_TRANSIENTWINDOW (acrylic)

	// DWMWA_COLOR_NONE is 0xFFFFFFFE, which does not fit a positive int32; as
	// a signed value it is -2. It tells DWM to keep its default caption color.
	dwmwaColorNone int32 = -2
)

type point32 struct{ X, Y int32 }
type size32 struct{ CX, CY int32 }
type winRect struct{ Left, Top, Right, Bottom int32 }

type winMsg struct {
	HWnd     uintptr
	Message  uint32
	WParam   uintptr
	LParam   uintptr
	Time     uint32
	Pt       point32
	LPrivate uint32
}

type wndClassEx struct {
	CbSize        uint32
	Style         uint32
	LpfnWndProc   uintptr
	CbClsExtra    int32
	CbWndExtra    int32
	HInstance     uintptr
	HIcon         uintptr
	HCursor       uintptr
	HbrBackground uintptr
	LpszMenuName  *uint16
	LpszClassName *uint16
	HIconSm       uintptr
}

type blendFunction struct {
	BlendOp             byte
	BlendFlags          byte
	SourceConstantAlpha byte
	AlphaFormat         byte
}

type bitmapInfoHeader struct {
	BiSize          uint32
	BiWidth         int32
	BiHeight        int32
	BiPlanes        uint16
	BiBitCount      uint16
	BiCompression   uint32
	BiSizeImage     uint32
	BiXPelsPerMeter int32
	BiYPelsPerMeter int32
	BiClrUsed       uint32
	BiClrImportant  uint32
}

type bitmapInfo struct {
	Header bitmapInfoHeader
	Colors [3]uint32
}

type iconInfo struct {
	FIcon    int32
	XHotspot uint32
	YHotspot uint32
	HbmMask  uintptr
	HbmColor uintptr
}

type trackMouseEvent struct {
	CbSize      uint32
	DwFlags     uint32
	HwndTrack   uintptr
	DwHoverTime uint32
}

type monitorInfo struct {
	CbSize    uint32
	RcMonitor winRect
	RcWork    winRect
	DwFlags   uint32
}

// monitorInfoEx is MONITORINFOEXW: the extra SzDevice field is the stable
// identity used by v3 state. Enumeration order is never persisted.
type monitorInfoEx struct {
	CbSize    uint32
	RcMonitor winRect
	RcWork    winRect
	DwFlags   uint32
	SzDevice  [32]uint16
}

const (
	monitorPrimaryFlag = 1
	dpiEffective       = 0 // MDT_EFFECTIVE_DPI for GetDpiForMonitor
)

type minMaxInfo struct {
	PtReserved     point32
	PtMaxSize      point32
	PtMaxPosition  point32
	PtMinTrackSize point32
	PtMaxTrackSize point32
}

type guid struct {
	Data1 uint32
	Data2 uint16
	Data3 uint16
	Data4 [8]byte
}

type notifyIconData struct {
	CbSize           uint32
	HWnd             uintptr
	UID              uint32
	UFlags           uint32
	UCallbackMessage uint32
	HIcon            uintptr
	SzTip            [128]uint16
	DwState          uint32
	DwStateMask      uint32
	SzInfo           [256]uint16
	UVersion         uint32
	SzInfoTitle      [64]uint16
	DwInfoFlags      uint32
	GuidItem         guid
	HBalloonIcon     uintptr
}

func utf16Ptr(s string) *uint16 {
	p, err := syscall.UTF16PtrFromString(s)
	if err != nil {
		empty, _ := syscall.UTF16PtrFromString("")
		return empty
	}
	return p
}

// unsafePointer exists so non-syscall files can pass Go pointers to Win32
// without importing unsafe themselves.
func unsafePointer(p *uint16) unsafe.Pointer { return unsafe.Pointer(p) }

func syscallUTF16ToString(buf []uint16) string { return syscall.UTF16ToString(buf) }

// winLongIndex passes a negative Get/SetWindowLong index through the syscall
// ABI, where Win32 reads it back as a 32-bit signed int.
func winLongIndex(index int32) uintptr { return uintptr(index) }

func loword(v uintptr) uint32 { return uint32(v & 0xFFFF) }
func hiword(v uintptr) uint32 { return uint32((v >> 16) & 0xFFFF) }

func rectFromWin(r winRect) rect {
	return rect{X: r.Left, Y: r.Top, W: r.Right - r.Left, H: r.Bottom - r.Top}
}

func winRectFrom(r rect) winRect {
	return winRect{Left: r.X, Top: r.Y, Right: r.X + r.W, Bottom: r.Y + r.H}
}

func getCursorPos() point32 {
	var pt point32
	procGetCursorPos.Call(uintptr(unsafe.Pointer(&pt)))
	return pt
}

// packedPointArg packs a POINT the way the 64-bit ABI passes it by value:
// x in the low 32 bits, y in the high 32. Passing a pointer instead makes
// Windows read the address as coordinates, which resolves to whatever monitor
// happens to contain that nonsense point (usually the primary one) — that bug
// pinned the bubble's snap-back to the primary monitor after a drag.
func packedPointArg(pt point32) uintptr {
	return uintptr(uint32(pt.X)) | uintptr(uint32(pt.Y))<<32
}

// workAreaFor returns the work area (screen minus taskbar) of the monitor that
// contains pt.
func workAreaFor(pt point32) rect {
	var mi monitorInfo
	mi.CbSize = uint32(unsafe.Sizeof(mi))
	hmon, _, _ := procMonitorFromPoint.Call(packedPointArg(pt), monitorDefaultToNearest)
	if hmon == 0 {
		return rect{}
	}
	if r, _, _ := procGetMonitorInfoW.Call(hmon, uintptr(unsafe.Pointer(&mi))); r == 0 {
		return rect{}
	}
	return rectFromWin(mi.RcWork)
}

func primaryWorkArea() rect {
	return workAreaFor(point32{X: 0, Y: 0})
}

var (
	deskEnumMu      sync.Mutex
	deskEnumScratch []deskMonitor
)

var enumDeskMonitorsCb = syscall.NewCallback(func(hMon, hdc uintptr, lprc *winRect, data uintptr) uintptr {
	var mi monitorInfoEx
	mi.CbSize = uint32(unsafe.Sizeof(mi))
	if r, _, _ := procGetMonitorInfoW.Call(hMon, uintptr(unsafe.Pointer(&mi))); r != 0 {
		var dx, dy uint32
		if r, _, _ := procGetDpiForMonitor.Call(hMon, uintptr(dpiEffective),
			uintptr(unsafe.Pointer(&dx)), uintptr(unsafe.Pointer(&dy))); r == 0 || dx == 0 {
			dx = 96
		}
		deskEnumScratch = append(deskEnumScratch, deskMonitor{
			Name:    syscall.UTF16ToString(mi.SzDevice[:]),
			Primary: mi.DwFlags&monitorPrimaryFlag != 0,
			Work:    rectFromWin(mi.RcWork),
			DPI:     dx,
		})
	}
	return 1
})

// enumerateDeskMonitors mirrors screen-helper's Win32 pattern: device name,
// primary flag, work rect and effective DPI. The order is deliberately not
// used as identity by the placement model.
func enumerateDeskMonitors() []deskMonitor {
	deskEnumMu.Lock()
	defer deskEnumMu.Unlock()
	deskEnumScratch = deskEnumScratch[:0]
	procEnumDisplayMonitors.Call(0, 0, enumDeskMonitorsCb, 0)
	out := append([]deskMonitor(nil), deskEnumScratch...)
	if len(out) == 0 {
		out = []deskMonitor{{
			Name:    `\\.\DISPLAY1`,
			Primary: true,
			Work:    primaryWorkArea(),
			DPI:     systemDPI(),
		}}
	}
	return out
}

func windowRectOf(hwnd uintptr) rect {
	var r winRect
	if ret, _, _ := procGetWindowRect.Call(hwnd, uintptr(unsafe.Pointer(&r))); ret == 0 {
		return rect{}
	}
	return rectFromWin(r)
}

// clientRectOf returns the window's client rectangle. After the panel drops its
// non-client area this equals the whole window.
func clientRectOf(hwnd uintptr) winRect {
	var r winRect
	if ret, _, _ := procGetClientRect.Call(hwnd, uintptr(unsafe.Pointer(&r))); ret == 0 {
		return winRect{}
	}
	return r
}

func screenToClient(hwnd uintptr, pt point32) point32 {
	procScreenToClient.Call(hwnd, uintptr(unsafe.Pointer(&pt)))
	return pt
}

// pointFromLParam unpacks the signed 16-bit screen coordinates packed into the
// lParam of WM_NCHITTEST and friends.
func pointFromLParam(lp uintptr) point32 {
	return point32{X: int32(int16(loword(lp))), Y: int32(int16(hiword(lp)))}
}

// clearClassBackground gives the window class a null background brush so no
// opaque class paint covers the DWM backdrop. The WebView2 class already
// registers one; this keeps that guarantee if the binding ever changes. It is a
// no-op on 32-bit builds, which export SetClassLongW instead.
func clearClassBackground(hwnd uintptr) {
	if unsafe.Sizeof(uintptr(0)) != 8 {
		return
	}
	procSetClassLongPtrW.Call(hwnd, winLongIndex(gclpHbrBackground), 0)
}

func setWindowPos(hwnd uintptr, insertAfter uintptr, r rect, flags uint32) {
	procSetWindowPos.Call(hwnd, insertAfter, uintptr(r.X), uintptr(r.Y), uintptr(r.W), uintptr(r.H), uintptr(flags))
}

func showWindow(hwnd uintptr, cmd int32) {
	procShowWindow.Call(hwnd, uintptr(cmd))
}

// clearWindowTitle empties the window text. The panel renders its own header,
// so when a build still draws a native caption there is no title text for it to
// paint. The tray keeps its own tooltip independently.
func clearWindowTitle(hwnd uintptr) {
	procSetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(utf16Ptr(""))))
}

func isWindowVisible(hwnd uintptr) bool {
	r, _, _ := procIsWindowVisible.Call(hwnd)
	return r != 0
}

func getDpiForWindow(hwnd uintptr) uint32 {
	if r, _, _ := procGetDpiForWindow.Call(hwnd); r > 0 {
		return uint32(r)
	}
	return systemDPI()
}

func systemDPI() uint32 {
	if r, _, _ := procGetDpiForSystem.Call(); r > 0 {
		return uint32(r)
	}
	return 96
}

// enableDPIAwareness asks for per-monitor v2 so the bubble and panel stay crisp
// on scaled displays. Every call is best-effort: older Windows falls back.
func enableDPIAwareness() {
	const perMonitorAwareV2 = ^uintptr(3) // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 == -4
	if r, _, _ := procSetProcessDpiCtx.Call(perMonitorAwareV2); r != 0 {
		return
	}
	procSetProcessDPIAware.Call()
}

// scale converts a 96-DPI logical value to physical pixels.
func scaleFor(dpi uint32, logical int32) int32 {
	if dpi == 0 {
		dpi = 96
	}
	return int32(float64(logical)*float64(dpi)/96.0 + 0.5)
}

func messageBox(text, caption string, flags uint32) {
	procMessageBoxW.Call(0, uintptr(unsafe.Pointer(utf16Ptr(text))), uintptr(unsafe.Pointer(utf16Ptr(caption))), uintptr(flags))
}

// createMessageIcon builds an HICON from a straight-alpha BGRA buffer.
func createMessageIcon(size int, bgra []byte) uintptr {
	hdc, _, _ := procGetDC.Call(0)
	if hdc == 0 {
		return 0
	}
	defer procReleaseDC.Call(0, hdc)
	memDC, _, _ := procCreateCompatibleDC.Call(hdc)
	if memDC == 0 {
		return 0
	}
	defer procDeleteDC.Call(memDC)

	bmi := bitmapInfo{Header: bitmapInfoHeader{
		BiSize:        uint32(unsafe.Sizeof(bitmapInfoHeader{})),
		BiWidth:       int32(size),
		BiHeight:      -int32(size),
		BiPlanes:      1,
		BiBitCount:    32,
		BiCompression: biRGB,
	}}
	var bits uintptr
	bmp, _, _ := procCreateDIBSection.Call(memDC, uintptr(unsafe.Pointer(&bmi)), dibRGBColors, uintptr(unsafe.Pointer(&bits)), 0, 0)
	if bmp == 0 || bits == 0 {
		return 0
	}
	copyToPtr(bits, bgra)
	procSelectObject.Call(memDC, bmp)

	mask, _, _ := procCreateBitmap.Call(uintptr(size), uintptr(size), 1, 1, 0)
	if mask == 0 {
		procDeleteObject.Call(bmp)
		return 0
	}
	ii := iconInfo{FIcon: 1, HbmMask: mask, HbmColor: bmp}
	icon, _, _ := procCreateIconIndirect.Call(uintptr(unsafe.Pointer(&ii)))
	procDeleteObject.Call(mask)
	procDeleteObject.Call(bmp)
	return icon
}

// copyToPtr writes Go bytes into an address Win32 handed us (a DIB's pixel
// buffer, an lParam struct). It goes through RtlMoveMemory so vet sees a
// pointer-to-uintptr conversion in a syscall, never the unsafe uintptr-to-
// pointer cast the unsafeptr analyser rejects.
func copyToPtr(dst uintptr, data []byte) {
	if dst == 0 || len(data) == 0 {
		return
	}
	procRtlMoveMemory.Call(dst, uintptr(unsafe.Pointer(&data[0])), uintptr(len(data)))
}

// copyFromPtr reads a Win32 address into a Go buffer.
func copyFromPtr(dst unsafe.Pointer, src uintptr, size uintptr) {
	if dst == nil || src == 0 || size == 0 {
		return
	}
	procRtlMoveMemory.Call(uintptr(dst), src, size)
}

// unsafeBytes exposes the raw bytes of a fixed-layout struct for a syscall copy.
func unsafeBytes[T any](v *T) []byte {
	return unsafe.Slice((*byte)(unsafe.Pointer(v)), int(unsafe.Sizeof(*v)))
}
