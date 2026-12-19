//go:build windows

package main

// Native capture overlay (WP-08C): one borderless top-most window covers the
// whole virtual desktop and paints the frozen capture at screen size. The
// owner hovers a real window or drags a region directly on the screen, like
// the Windows snipping tool; the panel stays hidden until the result returns.
//
// Geometry and pixel rules live in capture_overlay.go and are tested without a
// display; this file owns the Win32 window, message loop and GDI painting.

import (
	"fmt"
	"image/png"
	"os"
	"runtime"
	"sync"
	"syscall"
	"unsafe"
)

const (
	captureOverlayClass = "IDUPICaptureOverlay"

	idcCross = 32515

	wmKeyDown  = 0x0100
	wmSetFocus = 0x0007
	vkEscape   = 0x1B
	vkReturn   = 0x0D

	wsExAppWindow = 0x00040000
	srcCopy               = 0x00CC0020
	dwmCloaked           = 14
	dwmExtendedFrame     = 9
)

var (
	procStretchDIBits         = gdi32.NewProc("StretchDIBits")
	procBitBlt                = gdi32.NewProc("BitBlt")
	procCreateCompatibleBitmap = gdi32.NewProc("CreateCompatibleBitmap")
	procEnumWindows           = user32.NewProc("EnumWindows")
	procGetWindowTextW  = user32.NewProc("GetWindowTextW")
	procGetWindowThreadProcessID = user32.NewProc("GetWindowThreadProcessId")
	procIsIconic        = user32.NewProc("IsIconic")
	procSetFocus        = user32.NewProc("SetFocus")
	procInvalidateRect  = user32.NewProc("InvalidateRect")
	procBeginPaint      = user32.NewProc("BeginPaint")
	procEndPaint        = user32.NewProc("EndPaint")
	procCreateSolidBrush = gdi32.NewProc("CreateSolidBrush")
	procDrawTextW       = user32.NewProc("DrawTextW")
	procSetTextColor    = gdi32.NewProc("SetTextColor")
	procSetBkMode       = gdi32.NewProc("SetBkMode")
	procDwmGetWindowAttribute = dwmapi.NewProc("DwmGetWindowAttribute")
)

// paintStruct is PAINTSTRUCT, opaque except for the HDC the window uses.
type paintStruct struct {
	Hdc       uintptr
	Erase     int32
	RcPaint   winRect
	Restore   int32
	IncUpdate int32
	Reserved  [32]byte
}

// captureOverlayState is the one overlay alive at a time. The window
// procedure runs on the same locked thread as the loop, so no lock is needed.
type captureOverlayState struct {
	hwnd   uintptr
	origin rect

	base []byte // BGRA rows of the frozen capture
	dim  []byte // the same rows darkened
	imgW int
	imgH int

	windows []overlayWindow
	hover   int

	dragging  bool
	dragStart overlayPoint
	dragEnd   overlayPoint

	selection    rect
	hasSelection bool
	cancelled    bool
}

var (
	activeCaptureOverlay *captureOverlayState
	captureClassOnce     sync.Once
	captureWndProc       = syscall.NewCallback(captureOverlayProc)
	captureEnumProc      = syscall.NewCallback(captureEnumWindow)
	captureEnumWindows   []overlayWindow
	captureEnumBounds    rect
)

// startCaptureOverlay runs one overlay off the WebView thread and reports the
// choice back into the page. A second request while one is open is ignored.
func (a *app) startCaptureOverlay(path string) {
	a.captureMu.Lock()
	if a.captureOpen {
		a.captureMu.Unlock()
		return
	}
	a.captureOpen = true
	a.captureMu.Unlock()
	go func() {
		selection, ok := runCaptureOverlay(path)
		a.captureMu.Lock()
		a.captureOpen = false
		a.captureMu.Unlock()
		if a.panel != nil {
			a.panel.evalCaptureResult(selection, ok)
		}
	}()
}

// runCaptureOverlay shows the overlay for one frozen capture and returns the
// chosen screen rectangle. The image file is consumed here and deleted.
func runCaptureOverlay(path string) (rect, bool) {
	file, err := os.Open(path)
	if err != nil {
		return rect{}, false
	}
	img, err := png.Decode(file)
	_ = file.Close()
	_ = os.Remove(path)
	if err != nil {
		return rect{}, false
	}
	bounds := virtualScreenRect()
	if !bounds.valid() {
		return rect{}, false
	}
	base, width, height := bgraOf(img)
	if width < 2 || height < 2 {
		return rect{}, false
	}

	runtime.LockOSThread()
	defer runtime.UnlockOSThread()

	state := &captureOverlayState{
		origin:  bounds,
		base:    base,
		dim:     dimBGRA(base, 35),
		imgW:    width,
		imgH:    height,
		windows: listOverlayWindows(bounds),
		hover:   -1,
	}
	activeCaptureOverlay = state
	defer func() { activeCaptureOverlay = nil }()

	captureClassOnce.Do(registerCaptureClass)
	hinst, _, _ := procGetModuleHandleW.Call(0)
	className := utf16Ptr(captureOverlayClass)
	hwnd, _, _ := procCreateWindowExW.Call(
		uintptr(wsExTopmost|wsExToolWindow),
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI capture"))),
		uintptr(wsPopup|wsVisible),
		uintptr(bounds.X), uintptr(bounds.Y), uintptr(bounds.W), uintptr(bounds.H),
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		return rect{}, false
	}
	state.hwnd = hwnd
	showWindow(hwnd, swShow)
	procSetForegroundWindow.Call(hwnd)
	procSetFocus.Call(hwnd)

	var msg winMsg
	for {
		ret, _, _ := procGetMessageW.Call(uintptr(unsafe.Pointer(&msg)), 0, 0, 0)
		if int32(ret) <= 0 {
			break
		}
		procTranslateMessage.Call(uintptr(unsafe.Pointer(&msg)))
		procDispatchMessageW.Call(uintptr(unsafe.Pointer(&msg)))
	}
	procDestroyWindow.Call(hwnd)
	if state.cancelled || !state.hasSelection {
		return rect{}, false
	}
	return state.selection, true
}

func registerCaptureClass() {
	hinst, _, _ := procGetModuleHandleW.Call(0)
	cursor, _, _ := procLoadCursorW.Call(0, idcCross)
	wc := wndClassEx{
		CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		Style:         csHRedraw | csVRedraw,
		LpfnWndProc:   captureWndProc,
		HInstance:     hinst,
		HCursor:       cursor,
		LpszClassName: utf16Ptr(captureOverlayClass),
	}
	procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))
}

func captureOverlayProc(hwnd, msg, wp, lp uintptr) uintptr {
	state := activeCaptureOverlay
	x := int32(int16(lp & 0xffff))
	y := int32(int16((lp >> 16) & 0xffff))
	switch msg {
	case wmEraseBkgnd:
		return 1
	case wmPaint:
		var ps paintStruct
		hdc, _, _ := procBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		if state != nil {
			state.paint(hdc)
		}
		procEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		return 0
	case wmMouseMove:
		if state != nil {
			state.onMove(x, y)
		}
		return 0
	case wmLButtonDown:
		if state != nil {
			state.onDown(x, y)
			procSetCapture.Call(hwnd)
		}
		return 0
	case wmLButtonUp:
		if state != nil {
			state.onUp(x, y)
			procReleaseCapture.Call()
		}
		return 0
	case wmRButtonUp:
		if state != nil {
			state.cancelled = true
			state.finish()
		}
		return 0
	case wmKeyDown:
		if state != nil {
			state.onKey(uint16(wp))
		}
		return 0
	case wmDestroy:
		procPostQuitMessage.Call(0)
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

func (s *captureOverlayState) finish() {
	procPostMessageW.Call(s.hwnd, wmClose, 0, 0)
}

func (s *captureOverlayState) invalidate() {
	procInvalidateRect.Call(s.hwnd, 0, 0)
}

func (s *captureOverlayState) onMove(x, y int32) {
	if s.dragging {
		s.dragEnd = screenPoint(s.origin, overlayPoint{X: x, Y: y})
		s.invalidate()
		return
	}
	hover := windowAt(s.windows, s.origin.X+x, s.origin.Y+y)
	if hover != s.hover {
		s.hover = hover
		s.invalidate()
	}
}

func (s *captureOverlayState) onDown(x, y int32) {
	s.dragging = true
	// Mouse coordinates are client-relative; selections are screen-relative.
	s.dragStart = screenPoint(s.origin, overlayPoint{X: x, Y: y})
	s.dragEnd = s.dragStart
	s.hover = -1
	s.invalidate()
}

func (s *captureOverlayState) onUp(x, y int32) {
	if !s.dragging {
		return
	}
	s.dragging = false
	s.dragEnd = screenPoint(s.origin, overlayPoint{X: x, Y: y})
	if selection, ok := normalizeDrag(s.dragStart, s.dragEnd, s.origin, 6); ok {
		s.selection = selection
		s.hasSelection = true
		s.finish()
		return
	}
	// A click selects the window under it; the bare desktop means everything.
	if hover := windowAt(s.windows, s.origin.X+x, s.origin.Y+y); hover >= 0 {
		s.selection = clampSelection(s.windows[hover].Rect, s.origin)
	} else {
		s.selection = s.origin
	}
	s.hasSelection = s.selection.valid()
	s.finish()
}

func (s *captureOverlayState) onKey(key uint16) {
	switch key {
	case vkEscape:
		s.cancelled = true
		s.finish()
	case vkReturn:
		if s.dragging {
			if selection, ok := normalizeDrag(s.dragStart, s.dragEnd, s.origin, 6); ok {
				s.selection = selection
				s.hasSelection = true
			}
		} else if s.hover >= 0 {
			s.selection = clampSelection(s.windows[s.hover].Rect, s.origin)
			s.hasSelection = s.selection.valid()
		} else {
			s.selection = s.origin
			s.hasSelection = true
		}
		s.finish()
	}
}

// highlightRect is what stays bright: the drag in progress, or the hovered
// window. Empty means nothing is pointed at yet.
func (s *captureOverlayState) highlightRect() rect {
	if s.dragging {
		if selection, ok := normalizeDrag(s.dragStart, s.dragEnd, s.origin, 2); ok {
			return selection
		}
		return rect{}
	}
	if s.hover >= 0 {
		return clampSelection(s.windows[s.hover].Rect, s.origin)
	}
	return rect{}
}

func (s *captureOverlayState) bitmapInfo() bitmapInfo {
	return bitmapInfo{Header: bitmapInfoHeader{
		BiSize:        uint32(unsafe.Sizeof(bitmapInfoHeader{})),
		BiWidth:       int32(s.imgW),
		BiHeight:      -int32(s.imgH), // top-down rows, matching bgraOf
		BiPlanes:      1,
		BiBitCount:    32,
		BiCompression: biRGB,
	}}
}

func (s *captureOverlayState) blit(hdc uintptr, source []byte, sourceRect rect, dest rect, bmi *bitmapInfo) {
	if !dest.valid() || !sourceRect.valid() {
		return
	}
	procStretchDIBits.Call(
		hdc,
		uintptr(dest.X-s.origin.X), uintptr(dest.Y-s.origin.Y),
		uintptr(dest.W), uintptr(dest.H),
		uintptr(sourceRect.X), uintptr(sourceRect.Y),
		uintptr(sourceRect.W), uintptr(sourceRect.H),
		uintptr(unsafe.Pointer(&source[0])),
		uintptr(unsafe.Pointer(bmi)), dibRGBColors, srcCopy,
	)
}

// imageRect maps a screen rectangle to the frozen image's pixels.
func (s *captureOverlayState) imageRect(screen rect) rect {
	x := (screen.X - s.origin.X) * int32(s.imgW) / s.origin.W
	y := (screen.Y - s.origin.Y) * int32(s.imgH) / s.origin.H
	w := screen.W * int32(s.imgW) / s.origin.W
	h := screen.H * int32(s.imgH) / s.origin.H
	return rect{X: x, Y: y, W: w, H: h}
}

func (s *captureOverlayState) paint(hdc uintptr) {
	// Double-buffer: compose into memory, then present in one blit. Without
	// this the dim-then-bright sequence is visible as a "loading" flash while
	// dragging over a large/high-DPI desktop.
	memDC, _, _ := procCreateCompatibleDC.Call(hdc)
	if memDC == 0 {
		s.paintScene(hdc)
		return
	}
	defer procDeleteDC.Call(memDC)
	bmp, _, _ := procCreateCompatibleBitmap.Call(hdc, uintptr(s.origin.W), uintptr(s.origin.H))
	if bmp == 0 {
		s.paintScene(hdc)
		return
	}
	prev, _, _ := procSelectObject.Call(memDC, bmp)
	s.paintScene(memDC)
	procBitBlt.Call(hdc, 0, 0, uintptr(s.origin.W), uintptr(s.origin.H), memDC, 0, 0, srcCopy)
	procSelectObject.Call(memDC, prev)
	procDeleteObject.Call(bmp)
}

func (s *captureOverlayState) paintScene(hdc uintptr) {
	bmi := s.bitmapInfo()
	highlight := s.highlightRect()
	if !highlight.valid() {
		s.blit(hdc, s.base, rect{X: 0, Y: 0, W: int32(s.imgW), H: int32(s.imgH)}, s.origin, &bmi)
		return
	}
	s.blit(hdc, s.dim, rect{X: 0, Y: 0, W: int32(s.imgW), H: int32(s.imgH)}, s.origin, &bmi)
	s.blit(hdc, s.base, s.imageRect(highlight), highlight, &bmi)
	s.frame(hdc, highlight, 0x00FF867C)
	label := fmt.Sprintf("%d × %d", highlight.W, highlight.H)
	if !s.dragging && s.hover >= 0 && s.windows[s.hover].Title != "" {
		label = s.windows[s.hover].Title
	}
	s.text(hdc, label, highlight)
}

func (s *captureOverlayState) frame(hdc uintptr, r rect, color uint32) {
	brush, _, _ := procCreateSolidBrush.Call(uintptr(color))
	if brush == 0 {
		return
	}
	defer procDeleteObject.Call(brush)
	box := winRect{
		Left:   r.X - s.origin.X,
		Top:    r.Y - s.origin.Y,
		Right:  r.X - s.origin.X + r.W,
		Bottom: r.Y - s.origin.Y + r.H,
	}
	fill := func(strip winRect) {
		procFillRect.Call(hdc, uintptr(unsafe.Pointer(&strip)), brush)
	}
	const thickness = 2
	fill(winRect{box.Left, box.Top, box.Right, box.Top + thickness})
	fill(winRect{box.Left, box.Bottom - thickness, box.Right, box.Bottom})
	fill(winRect{box.Left, box.Top, box.Left + thickness, box.Bottom})
	fill(winRect{box.Right - thickness, box.Top, box.Right, box.Bottom})
}

func (s *captureOverlayState) text(hdc uintptr, label string, r rect) {
	if label == "" {
		return
	}
	if len(label) > 70 {
		label = label[:70]
	}
	box := winRect{
		Left:   r.X - s.origin.X + 4,
		Top:    r.Y - s.origin.Y + 4,
		Right:  r.X - s.origin.X + 4 + int32(len(label))*8 + 12,
		Bottom: r.Y - s.origin.Y + 24,
	}
	brush, _, _ := procCreateSolidBrush.Call(0x00101010)
	if brush != 0 {
		procFillRect.Call(hdc, uintptr(unsafe.Pointer(&box)), brush)
		procDeleteObject.Call(brush)
	}
	textRect := box
	textRect.Left += 6
	procSetBkMode.Call(hdc, 1) // TRANSPARENT
	procSetTextColor.Call(hdc, 0x00FFFFFF)
	procDrawTextW.Call(
		hdc,
		uintptr(unsafe.Pointer(utf16Ptr(label))),
		uintptr(len([]rune(label))),
		uintptr(unsafe.Pointer(&textRect)),
		uintptr(0x24), // DT_SINGLELINE | DT_VCENTER
	)
}

// listOverlayWindows enumerates visible top-level windows in z-order. The
// blocklist lives on the server; here only windows the owner can see and
// point at are listed.
func listOverlayWindows(bounds rect) []overlayWindow {
	captureEnumWindows = nil
	captureEnumBounds = bounds
	procEnumWindows.Call(captureEnumProc, 0)
	return captureEnumWindows
}

func captureEnumWindow(hwnd, _ uintptr) uintptr {
	if len(captureEnumWindows) >= 200 {
		return 0
	}
	if visible, _, _ := procIsWindowVisible.Call(hwnd); visible == 0 {
		return 1
	}
	if iconic, _, _ := procIsIconic.Call(hwnd); iconic != 0 {
		return 1
	}
	var pid uint32
	procGetWindowThreadProcessID.Call(hwnd, uintptr(unsafe.Pointer(&pid)))
	if pid == uint32(os.Getpid()) {
		return 1 // the overlay itself, the bubble and the hidden panel
	}
	if exStyle, _, _ := procGetWindowLongPtrW.Call(hwnd, winLongIndex(gwlExStyle)); exStyle&wsExToolWindow != 0 && exStyle&wsExAppWindow == 0 {
		return 1
	}
	var cloaked uint32
	if res, _, _ := procDwmGetWindowAttribute.Call(hwnd, dwmCloaked, uintptr(unsafe.Pointer(&cloaked)), unsafe.Sizeof(cloaked)); res == 0 && cloaked != 0 {
		return 1
	}
	var frame winRect
	if res, _, _ := procDwmGetWindowAttribute.Call(hwnd, dwmExtendedFrame, uintptr(unsafe.Pointer(&frame)), unsafe.Sizeof(frame)); res != 0 {
		if ok, _, _ := procGetWindowRect.Call(hwnd, uintptr(unsafe.Pointer(&frame))); ok == 0 {
			return 1
		}
	}
	windowRect := rect{X: frame.Left, Y: frame.Top, W: frame.Right - frame.Left, H: frame.Bottom - frame.Top}
	if !windowRect.valid() || overlapArea(windowRect, captureEnumBounds) == 0 {
		return 1
	}
	var title [256]uint16
	titleLen, _, _ := procGetWindowTextW.Call(hwnd, uintptr(unsafe.Pointer(&title[0])), uintptr(len(title)))
	captureEnumWindows = append(captureEnumWindows, overlayWindow{
		Rect:  windowRect,
		Title: syscall.UTF16ToString(title[:titleLen]),
	})
	return 1
}

// virtualScreenRect is the whole desktop in physical pixels, every monitor
// and taskbar included: exactly what the frozen capture shows.
func virtualScreenRect() rect {
	x, _, _ := procGetSystemMetrics.Call(76) // SM_XVIRTUALSCREEN
	y, _, _ := procGetSystemMetrics.Call(77) // SM_YVIRTUALSCREEN
	w, _, _ := procGetSystemMetrics.Call(78) // SM_CXVIRTUALSCREEN
	h, _, _ := procGetSystemMetrics.Call(79) // SM_CYVIRTUALSCREEN
	return rect{X: int32(x), Y: int32(y), W: int32(w), H: int32(h)}
}
