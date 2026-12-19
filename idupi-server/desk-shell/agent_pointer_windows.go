//go:build windows

package main

import (
	"sync"
	"syscall"
	"time"
	"unsafe"
)

// The agent's own pointer: a small click-through layered arrow the shell
// draws at the target of each computer action, so the owner can follow what
// the agent is doing without the physical mouse being taken away (the server
// also restores the real cursor after every pointer action). It lives on the
// bubble window's thread like the bubble itself; the SSE goroutine only
// stores the target in atomics and posts msgAgentPointer.

const (
	agentPointerClass  = "IDUPIDeskAgentPointer"
	agentPointerSize   = 40
	agentPointerHotX   = 3
	agentPointerHotY   = 3
	agentPointerIdleMs = 4000
)

var (
	agentPointerClassOnce sync.Once
	agentPointerWndProc   = syscall.NewCallback(agentPointerProc)
)

// agentArrowBGRA rasterises a white arrow with a dark outline into
// premultiplied BGRA rows (top-down), tip at the hotspot.
func agentArrowBGRA() []byte {
	type pt struct{ x, y float64 }
	poly := []pt{{3, 3}, {15, 31}, {21, 22}, {27, 34}, {31, 32}, {25, 20}, {35, 20}}
	size := agentPointerSize
	inside := func(px, py float64) bool {
		in := false
		for i, j := 0, len(poly)-1; i < len(poly); j = i {
			i++
			xi, yi := poly[j].x, poly[j].y
			xj, yj := poly[i-1].x, poly[i-1].y
			if (yi > py) != (yj > py) && px < (xj-xi)*(py-yi)/(yj-yi)+xi {
				in = !in
			}
		}
		return in
	}
	out := make([]byte, size*size*4)
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			cx, cy := float64(x)+0.5, float64(y)+0.5
			if !inside(cx, cy) {
				continue
			}
			offset := (y*size + x) * 4
			edge := !inside(cx+1, cy) || !inside(cx-1, cy) || !inside(cx, cy+1) || !inside(cx, cy-1)
			if edge {
				out[offset+0], out[offset+1], out[offset+2], out[offset+3] = 24, 24, 28, 255
			} else {
				out[offset+0], out[offset+1], out[offset+2], out[offset+3] = 255, 255, 255, 255
			}
		}
	}
	return out
}

// createAgentPointer builds the hidden layered arrow window and its DIB. It
// runs on the bubble window thread, like createBubble.
func (a *app) createAgentPointer() {
	agentPointerClassOnce.Do(func() {
		hinst, _, _ := procGetModuleHandleW.Call(0)
		_ = hinst
		cursor, _, _ := procLoadCursorW.Call(0, idcArrow)
		wc := wndClassEx{
			CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
			Style:         csHRedraw | csVRedraw,
			LpfnWndProc:   agentPointerWndProc,
			HCursor:       cursor,
			LpszClassName: utf16Ptr(agentPointerClass),
		}
		procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc)))
	})
	hinst, _, _ := procGetModuleHandleW.Call(0)
	className := utf16Ptr(agentPointerClass)
	exStyle := uintptr(wsExLayered | wsExTopmost | wsExToolWindow | wsExNoActivate | wsExTransparent)
	hwnd, _, _ := procCreateWindowExW.Call(
		exStyle,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI agent pointer"))),
		uintptr(wsPopup),
		0, 0, uintptr(agentPointerSize), uintptr(agentPointerSize),
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		return
	}
	a.agentPtrHWND.Store(hwnd)

	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return
	}
	defer procReleaseDC.Call(0, hdcScreen)
	memDC, _, _ := procCreateCompatibleDC.Call(hdcScreen)
	if memDC == 0 {
		return
	}
	bmi := bitmapInfo{Header: bitmapInfoHeader{
		BiSize:        uint32(unsafe.Sizeof(bitmapInfoHeader{})),
		BiWidth:       int32(agentPointerSize),
		BiHeight:      -int32(agentPointerSize),
		BiPlanes:      1,
		BiBitCount:    32,
		BiCompression: biRGB,
	}}
	var bits uintptr
	bmp, _, _ := procCreateDIBSection.Call(memDC, uintptr(unsafe.Pointer(&bmi)), dibRGBColors, uintptr(unsafe.Pointer(&bits)), 0, 0)
	if bmp == 0 || bits == 0 {
		procDeleteDC.Call(memDC)
		return
	}
	procSelectObject.Call(memDC, bmp)
	copyToPtr(bits, agentArrowBGRA())
	a.agentPtrDC = memDC
	a.agentPtrBmp = bmp
}

// agentPointerProc swallows everything: the arrow never takes input (it is
// click-through anyway) and never owns focus.
func agentPointerProc(hwnd, msg, wp, lp uintptr) uintptr {
	if msg == wmDestroy {
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

// showAgentPointer records a new agent target and asks the bubble thread to
// draw it. Safe from the SSE goroutine.
func (a *app) showAgentPointer(x, y int32) {
	a.agentPtrX.Store(x)
	a.agentPtrY.Store(y)
	a.agentPtrAtMillis.Store(time.Now().UnixMilli())
	a.agentPtrShow.Store(true)
	a.postAgentPointerSync()
}

func (a *app) hideAgentPointer() {
	a.agentPtrShow.Store(false)
	a.postAgentPointerSync()
}

func (a *app) postAgentPointerSync() {
	if hwnd := a.bubbleHWND.Load(); hwnd != 0 {
		procPostMessageW.Call(hwnd, msgAgentPointer, 0, 0)
	}
}

// applyAgentPointer runs on the bubble window thread: it shows, moves or
// hides the arrow from the atomics. The idle timeout is also enforced here
// (the dock timer calls it every 250 ms while resting).
func (a *app) applyAgentPointer() {
	hwnd := a.agentPtrHWND.Load()
	if hwnd == 0 || a.agentPtrDC == 0 {
		return
	}
	now := time.Now().UnixMilli()
	if a.agentPtrShow.Load() && now-a.agentPtrAtMillis.Load() > agentPointerIdleMs {
		a.agentPtrShow.Store(false)
	}
	if !a.agentPtrShow.Load() {
		if a.agentPtrVisible {
			showWindow(hwnd, swHide)
			a.agentPtrVisible = false
		}
		return
	}
	x := a.agentPtrX.Load() - agentPointerHotX
	y := a.agentPtrY.Load() - agentPointerHotY
	if a.agentPtrVisible && a.agentPtrApplied && x == a.agentPtrLastX && y == a.agentPtrLastY {
		return
	}
	a.agentPtrApplied = true
	a.agentPtrLastX = x
	a.agentPtrLastY = y
	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		return
	}
	defer procReleaseDC.Call(0, hdcScreen)
	ptDst := point32{X: x, Y: y}
	sz := size32{CX: int32(agentPointerSize), CY: int32(agentPointerSize)}
	ptSrc := point32{X: 0, Y: 0}
	blend := blendFunction{BlendOp: acSrcOver, SourceConstantAlpha: 255, AlphaFormat: acSrcAlpha}
	if !a.agentPtrVisible {
		showWindow(hwnd, swShowNoActivate)
		a.agentPtrVisible = true
	}
	procUpdateLayeredWindow.Call(
		hwnd, hdcScreen,
		uintptr(unsafe.Pointer(&ptDst)), uintptr(unsafe.Pointer(&sz)),
		a.agentPtrDC, uintptr(unsafe.Pointer(&ptSrc)), 0,
		uintptr(unsafe.Pointer(&blend)), ulwAlpha,
	)
}
