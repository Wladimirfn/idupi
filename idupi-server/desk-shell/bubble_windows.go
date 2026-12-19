//go:build windows

package main

import (
	"fmt"
	"syscall"
	"time"
	"unsafe"
)

// The bubble is a layered, always-on-top, frameless popup window. Its content
// is the pure-Go raster in sprite.go, uploaded with UpdateLayeredWindow, which
// gives per-pixel alpha: the circle is anti-aliased and its shadow floats,
// while fully transparent pixels let clicks and drops through.

var activeApp *app

const (
	bubbleClassName  = "IDUPIDeskBubble"
	swShowNoActivate = 4
)

func (a *app) createBubble() error {
	activeApp = a
	hinst, _, _ := procGetModuleHandleW.Call(0)
	cursor, _, _ := procLoadCursorW.Call(0, idcArrow)
	className := utf16Ptr(bubbleClassName)
	wc := wndClassEx{
		CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		Style:         csHRedraw | csVRedraw | csDblClks,
		LpfnWndProc:   syscall.NewCallback(bubbleWndProc),
		HInstance:     hinst,
		HCursor:       cursor,
		LpszClassName: className,
	}
	if r, _, callErr := procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		// The single-instance mutex keeps a second process out; a second class
		// registration inside one process would be a programming error, but it
		// is harmless to continue with the registered class.
		a.logf("burbuja: RegisterClassExW falló (%v)", callErr)
	}

	state := a.stateSnapshot()
	size := a.bubbleSize.Load()
	exStyle := uintptr(wsExLayered | wsExTopmost | wsExToolWindow | wsExNoActivate)
	hwnd, _, err := procCreateWindowExW.Call(
		exStyle,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI Desk"))),
		uintptr(wsPopup),
		uintptr(state.Bubble.X),
		uintptr(state.Bubble.Y),
		uintptr(size),
		uintptr(size),
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		return fmt.Errorf("CreateWindowExW devolvió 0 (%v)", err)
	}
	a.bubbleHWND.Store(hwnd)
	a.createAgentPointer()
	procDragAcceptFiles.Call(hwnd, 1)
	a.startDockTimer(hwnd)
	a.startBubbleAnimator()
	// Show first, then upload. The animator is parked while the window is
	// hidden, so the very first pixels must come from the frame it primed in
	// its constructor; uploading only after the window is visible keeps that
	// frame from being lost on a window that has not been shown yet.
	setWindowPos(hwnd, hWndTopMost, rect{X: state.Bubble.X, Y: state.Bubble.Y, W: size, H: size}, swpNoActivate|swpShowWindow)
	showWindow(hwnd, swShowNoActivate)
	a.drawBubble()
	// Wake the animator now that the window is visible: its next tick renders
	// and uploads a live frame without waiting for the hidden poll interval.
	a.requestRedraw()
	return nil
}

// uploadBubble pushes a premultiplied BGRA sprite to the layered window. The
// animator produces premultiplied frames directly, so no conversion happens on
// the window thread.
func (a *app) uploadBubble(bgra []byte) {
	hwnd := a.bubbleHWND.Load()
	size := int(a.bubbleSize.Load())
	if hwnd == 0 || size < 8 {
		return
	}
	if len(bgra) < size*size*4 {
		return
	}

	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return
	}
	defer procReleaseDC.Call(0, hdcScreen)
	hdcMem, _, _ := procCreateCompatibleDC.Call(hdcScreen)
	if hdcMem == 0 {
		return
	}
	defer procDeleteDC.Call(hdcMem)

	bmi := bitmapInfo{Header: bitmapInfoHeader{
		BiSize:        uint32(unsafe.Sizeof(bitmapInfoHeader{})),
		BiWidth:       int32(size),
		BiHeight:      -int32(size), // top-down rows, matching the raster
		BiPlanes:      1,
		BiBitCount:    32,
		BiCompression: biRGB,
	}}
	var bits uintptr
	bmp, _, _ := procCreateDIBSection.Call(hdcMem, uintptr(unsafe.Pointer(&bmi)), dibRGBColors, uintptr(unsafe.Pointer(&bits)), 0, 0)
	if bmp == 0 || bits == 0 {
		return
	}
	defer procDeleteObject.Call(bmp)
	procSelectObject.Call(hdcMem, bmp)
	copyToPtr(bits, bgra)

	ptDst := point32{X: a.bubbleOriginX(), Y: a.bubbleOriginY()}
	sz := size32{CX: int32(size), CY: int32(size)}
	// pptSrc names the origin of the source surface inside the bitmap. The
	// header marks it optional, but Windows 11 26H2 (build 26300) silently
	// accepts the call with NULL and composites nothing: every update returns
	// success and the window stays invisible. Always pass a real point.
	ptSrc := point32{X: 0, Y: 0}
	blend := blendFunction{BlendOp: acSrcOver, SourceConstantAlpha: 255, AlphaFormat: acSrcAlpha}
	ret, _, callErr := procUpdateLayeredWindow.Call(
		hwnd, hdcScreen,
		uintptr(unsafe.Pointer(&ptDst)), uintptr(unsafe.Pointer(&sz)),
		hdcMem, uintptr(unsafe.Pointer(&ptSrc)), 0,
		uintptr(unsafe.Pointer(&blend)), ulwAlpha,
	)
	if ret == 0 && !a.ulwFailureLogged {
		// One line is enough to tell an operator the bubble never reached the
		// screen; the redraw loop would otherwise repeat it every frame.
		a.ulwFailureLogged = true
		a.logf("burbuja: UpdateLayeredWindow falló (%v)", callErr)
	}
}

// bubbleOriginX/Y keeps the window where it is while the sprite changes. The
// position is read fresh instead of cached so a drag in flight is never fought.
func (a *app) bubbleOriginX() int32 {
	r := windowRectOf(a.bubbleHWND.Load())
	return r.X
}

func (a *app) bubbleOriginY() int32 {
	r := windowRectOf(a.bubbleHWND.Load())
	return r.Y
}

func bubbleWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	a := activeApp
	if a == nil {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	defer func() {
		if r := recover(); r != nil {
			a.logf("burbuja: pánico en WndProc, mensaje 0x%X", msg)
		}
	}()

	switch msg {
	case wmPaint:
		// Validate the update region even though the layered content is
		// uploaded with UpdateLayeredWindow. Returning without BeginPaint or
		// ValidateRect leaves the window invalid and Windows re-posts
		// WM_PAINT forever, spinning one core on the message loop.
		var ps paintStruct
		hdc, _, _ := procBeginPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		if hdc != 0 {
			procEndPaint.Call(hwnd, uintptr(unsafe.Pointer(&ps)))
		}
		return 0
	case msgRedraw:
		a.drawBubble()
		return 0
	case msgAgentPointer:
		a.applyAgentPointer()
		return 0
	case wmTimer:
		a.tickDock(hwnd)
		return 0
	case wmLButtonDown:
		a.markBubbleActivity()
		// An in-flight undock lands fully visible before anything else, so the
		// press owns a settled window.
		a.pressBubble(hwnd)
		// Pressing a docked circle brings it fully back before anything else,
		// matching ACTION_DOWN calling undock(true) on the phone.
		if a.bubbleDocked() {
			a.beginDockSlide(hwnd, false)
		}
		a.setDockDragging(false)
		mouseDown = true
		mouseMoved = false
		dragStartCursor = getCursorPos()
		dragLastCursor = dragStartCursor
		dragLastAt = time.Now()
		r := windowRectOf(hwnd)
		dragStartWindow = point32{X: r.X, Y: r.Y}
		procSetCapture.Call(hwnd)
		return 0
	case wmMouseMove:
		a.markBubbleActivity()
		// Hovering a docked circle slides it back out on the same edge.
		if a.bubbleDocked() {
			a.beginDockSlide(hwnd, false)
		}
		if !mouseTracking {
			mouseTracking = true
			tme := trackMouseEvent{CbSize: uint32(unsafe.Sizeof(trackMouseEvent{})), DwFlags: tmeLeave, HwndTrack: hwnd}
			procTrackMouseEvent.Call(uintptr(unsafe.Pointer(&tme)))
		}
		a.setHover(true)
		if mouseDown {
			if !mouseMoved {
				pt := getCursorPos()
				if abs32(pt.X-dragStartCursor.X)+abs32(pt.Y-dragStartCursor.Y) > 4 {
					mouseMoved = true
					a.setDockDragging(true)
					// Land any undock slide first: the drag owns the window from
					// the position the owner actually grabbed.
					a.pressBubble(hwnd)
					r := windowRectOf(hwnd)
					dragStartWindow = point32{X: r.X, Y: r.Y}
					dragStartCursor = pt
					dragLastCursor = pt
					dragLastAt = time.Now()
				}
			}
			if mouseMoved {
				pt := getCursorPos()
				dx, dy := pt.X-dragStartCursor.X, pt.Y-dragStartCursor.Y
				now := time.Now()
				a.dragBubble(float64(pt.X-dragLastCursor.X), float64(pt.Y-dragLastCursor.Y), now.Sub(dragLastAt).Seconds())
				dragLastCursor, dragLastAt = pt, now
				setWindowPos(hwnd, 0, rect{
					X: dragStartWindow.X + dx,
					Y: dragStartWindow.Y + dy,
					W: a.bubbleSize.Load(),
					H: a.bubbleSize.Load(),
				}, swpNoSize|swpNoZOrder|swpNoActivate)
				// An open panel follows the circle instead of staying behind.
				a.anchorPanelIfVisible()
			}
		}
		return 0
	case wmLButtonUp:
		if mouseDown {
			mouseDown = false
			a.setDockDragging(false)
			procReleaseCapture.Call()
			a.markBubbleActivity()
			if mouseMoved {
				a.snapBubbleToEdge(hwnd)
			} else {
				a.togglePanel("clic")
			}
		}
		return 0
	case wmLButtonDblClk:
		// Without CS_DBLCLKS the second click of a double-click arrived as a
		// fresh down/up pair and toggled the panel a second time: the open
		// animation then reversed into a close. The class now asks for real
		// double-click messages; swallowing this one (and not setting
		// mouseDown) makes the double-click a single toggle.
		return 0
	case wmMouseLeave:
		mouseTracking = false
		a.markBubbleActivity()
		a.setHover(false)
		return 0
	case wmRButtonUp:
		a.showTrayMenu()
		return 0
	case wmDropFiles:
		a.handleDroppedFiles(lp)
		return 0
	case wmDisplayChange, wmDpiChanged:
		a.reflowAfterDisplayChange()
		return 0
	case wmDestroy:
		a.stopDockTimer(hwnd)
		procPostQuitMessage.Call(0)
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

var (
	mouseDown       bool
	mouseMoved      bool
	mouseTracking   bool
	dragStartCursor point32
	dragStartWindow point32
	dragLastCursor  point32
	dragLastAt      time.Time
)

func defWindowProc(hwnd, msg, wp, lp uintptr) uintptr {
	r, _, _ := procDefWindowProcW.Call(hwnd, msg, wp, lp)
	return r
}

func abs32(v int32) int32 {
	if v < 0 {
		return -v
	}
	return v
}
