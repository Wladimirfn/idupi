//go:build windows

package main

import (
	"sync"
	"sync/atomic"
	"syscall"
	"time"
	"unsafe"
)

// The transient cell-division overlay: one layered, click-through, topmost
// window that covers the union of the bubble and panel rects. The runner
// rasterises frames on its own goroutine (never the window thread) and posts
// one at a time; the message loop only uploads the newest frame with
// UpdateLayeredWindow. The window never takes focus nor input: clicks fall
// through to the bubble or the panel while the transition plays.
const (
	cellOverlayClass = "IDUPIDeskCellDivision"
	msgCellFrame     = wmApp + 12

	// spiGetClientAreaAnimation is SystemParametersInfo's "show animations
	// inside windows" preference; with it off the transition is skipped.
	spiGetClientAreaAnimation = 0x1042

	// cellMaxPixels bounds the two reusable frame buffers; an absurd panel
	// rect (a corrupt state file) falls back to the instant show/hide.
	cellMaxPixels = 8_000_000
)

var (
	procSystemParametersInfoW = user32.NewProc("SystemParametersInfoW")
	activeCell                *cellDivision
)

// cellHooks are the one-shot side effects the runner fires exactly at the
// fluid's landmarks. If a transition aborts, the runner still fires every
// hook it has not fired yet, which is precisely the old show/hide behaviour.
type cellHooks struct {
	Drain      func() // open: the bubble starts draining at the pinch
	Reveal     func() // open: the panel appears under the expanded blob
	HideSource func() // close: the panel hides behind the first blob frame
	Absorb     func() // close: the bubble absorbs the water at the merge
}

// cellDivision owns the overlay window and its single runner.
type cellDivision struct {
	app  *app
	hwnd atomic.Uintptr

	mu       sync.Mutex
	frame    []byte // latest full frame, premultiplied BGRA
	frameW   int
	frameH   int
	frameX   int32
	frameY   int32
	frameGen int64
	hasData  bool

	pending atomic.Bool
	failed  atomic.Bool
	busy    atomic.Bool
	warned  atomic.Bool
	// sealed keeps the bubble's target fill drained from the open pinch (or
	// the close start) until the merge lands, even while the panel window is
	// hidden behind the blob and panelOpenNow would report it closed.
	sealed atomic.Bool

	ackMu sync.Mutex
	ack   chan int64

	stopCh   chan struct{}
	stopOnce sync.Once
	stopped  atomic.Bool

	// surface is created and used only on the window thread.
	surface cellSurface
}

type cellSurface struct {
	hdcMem uintptr
	bmp    uintptr
	prev   uintptr // bitmap that was selected before bmp; restored on release
	bits   uintptr
	w, h   int
}

// createCellOverlay creates the hidden overlay window. A failure leaves app.cell
// nil, so every open/close keeps using the instant path.
func (a *app) createCellOverlay() error {
	a.cell = &cellDivision{app: a, stopCh: make(chan struct{})}
	activeCell = a.cell

	hinst, _, _ := procGetModuleHandleW.Call(0)
	cursor, _, _ := procLoadCursorW.Call(0, idcArrow)
	className := utf16Ptr(cellOverlayClass)
	wc := wndClassEx{
		CbSize:        uint32(unsafe.Sizeof(wndClassEx{})),
		Style:         csHRedraw | csVRedraw,
		LpfnWndProc:   syscall.NewCallback(cellWndProc),
		HInstance:     hinst,
		HCursor:       cursor,
		LpszClassName: className,
	}
	if r, _, callErr := procRegisterClassExW.Call(uintptr(unsafe.Pointer(&wc))); r == 0 {
		a.logf("celldivision: RegisterClassExW falló (%v)", callErr)
	}
	exStyle := uintptr(wsExLayered | wsExTopmost | wsExToolWindow | wsExNoActivate | wsExTransparent)
	hwnd, _, err := procCreateWindowExW.Call(
		exStyle,
		uintptr(unsafe.Pointer(className)),
		uintptr(unsafe.Pointer(utf16Ptr("IDUPI Desk"))),
		uintptr(wsPopup),
		0, 0, 1, 1,
		0, 0, hinst, 0,
	)
	if hwnd == 0 {
		a.cell = nil
		activeCell = nil
		return err
	}
	a.cell.hwnd.Store(hwnd)
	a.logf("celldivision: lista")
	return nil
}

func cellWndProc(hwnd, msg, wp, lp uintptr) uintptr {
	c := activeCell
	if c == nil {
		return defWindowProc(hwnd, msg, wp, lp)
	}
	switch msg {
	case wmPaint:
		return 0
	case msgCellFrame:
		c.drawFrame()
		return 0
	}
	return defWindowProc(hwnd, msg, wp, lp)
}

// cellAnimationReady is the full gate: the overlay exists, the owner's Windows
// animation preference is on, and the shell is not quitting.
func (a *app) cellAnimationReady() bool {
	if a.cell == nil || a.cell.hwnd.Load() == 0 || a.cell.stopped.Load() {
		return false
	}
	return cellAnimationAllowed(clientAreaAnimationsEnabled(), true)
}

// clientAreaAnimationsEnabled reads SPI_GETCLIENTAREAANIMATION. A failed call
// means "unknown", which the caller treats as off: never animate on a guess.
func clientAreaAnimationsEnabled() bool {
	var enabled int32
	r, _, _ := procSystemParametersInfoW.Call(spiGetClientAreaAnimation, 0, uintptr(unsafe.Pointer(&enabled)), 0)
	return r != 0 && enabled != 0
}

func (a *app) cellBusy() bool { return a.cell != nil && a.cell.busy.Load() }

func (a *app) cellAccent() rgba {
	a.uiMu.Lock()
	defer a.uiMu.Unlock()
	return cellAccentFor(a.bubbleOptionsLocked())
}

// start plays one transition. It is the only entry point; it refuses while
// another transition owns the window or while the overlay is unavailable.
func (c *cellDivision) start(spec cellSpec, bounds rect, accent rgba, hooks cellHooks) bool {
	if c.hwnd.Load() == 0 || c.stopped.Load() {
		return false
	}
	if bounds.W <= 8 || bounds.H <= 8 || int64(bounds.W)*int64(bounds.H) > cellMaxPixels {
		return false
	}
	if !c.busy.CompareAndSwap(false, true) {
		return false
	}
	if spec.Direction == cellMerge {
		c.sealed.Store(true)
	}
	go c.run(spec, bounds, accent, hooks)
	return true
}

// run owns the clock, the raster and the side effects. A transition is at most
// 380 ms; every frame is computed from the real elapsed time, so a slow raster
// drops frames instead of stretching the animation.
func (c *cellDivision) run(spec cellSpec, bounds rect, accent rgba, hooks cellHooks) {
	defer c.finish()
	defer func() {
		if r := recover(); r != nil {
			c.app.logf("celldivision: pánico (%v)", r)
			c.hide()
		}
	}()
	timeline := cellTimelineFor(spec.Direction)
	w, h := int(bounds.W), int(bounds.H)
	render := make([]byte, w*h*4)
	var raster cellRaster

	fired := struct {
		pinch, reveal, hide, merge bool
	}{}
	fireDrain := func() {
		if !fired.pinch && hooks.Drain != nil {
			fired.pinch = true
			hooks.Drain()
		}
	}
	fireReveal := func() {
		if !fired.reveal && hooks.Reveal != nil {
			fired.reveal = true
			hooks.Reveal()
		}
	}
	fireHide := func() {
		if !fired.hide && hooks.HideSource != nil {
			fired.hide = true
			hooks.HideSource()
		}
	}
	fireAbsorb := func() {
		if !fired.merge && hooks.Absorb != nil {
			fired.merge = true
			hooks.Absorb()
		}
	}
	abort := func() {
		if c.warned.CompareAndSwap(false, true) {
			c.app.logf("celldivision: transición abortada; se usa el modo instantáneo")
		}
		c.hide()
		// Firing the still-pending hooks is the fallback: open shows the panel
		// and drains, close hides it and absorbs, exactly like today.
		if spec.Direction == cellSplit {
			fireDrain()
			fireReveal()
		} else {
			fireHide()
			fireAbsorb()
		}
	}

	// First frame, uploaded and acknowledged before the window is shown: the
	// overlay never flashes empty and the panel can hide behind real pixels.
	raster.renderTexture(render, bounds, cellFrameAt(spec, 0), accent)
	if !c.uploadFirst(render, bounds) {
		if c.stopped.Load() {
			c.hide()
			return
		}
		abort()
		return
	}
	if c.stopped.Load() {
		c.hide()
		return
	}
	setWindowPos(c.hwnd.Load(), hWndTopMost, bounds, swpNoActivate|swpShowWindow)
	if spec.Direction == cellMerge {
		fireHide()
	}

	start := time.Now()
	ticker := time.NewTicker(cellTickMillis * time.Millisecond)
	defer ticker.Stop()
	for {
		select {
		case <-c.stopCh:
			c.hide()
			return
		case <-ticker.C:
		}
		elapsed := time.Since(start).Seconds()
		t := elapsed / timeline.Duration
		if t >= 1 {
			break
		}
		if timeline.Pinch >= 0 && t >= timeline.Pinch {
			fireDrain()
		}
		if timeline.Merge >= 0 && t >= timeline.Merge {
			fireAbsorb()
		}
		if c.failed.Load() {
			abort()
			return
		}
		frame := cellFrameAt(spec, t)
		if timeline.Reveal >= 0 && t >= timeline.Reveal && !fired.reveal {
			// Upload the exact panel-rect frame before showing the window
			// underneath it: a queued older (smaller) blob would leave a
			// sliver of the panel visible around the water.
			raster.renderTexture(render, bounds, frame, accent)
			if !c.publishSync(render, bounds, 150*time.Millisecond) && c.failed.Load() {
				abort()
				return
			}
			if c.stopped.Load() {
				c.hide()
				return
			}
			fireReveal()
			continue
		}
		raster.renderTexture(render, bounds, frame, accent)
		c.publish(render, bounds)
	}
	if spec.Direction == cellSplit {
		fireDrain()
		fireReveal()
	} else {
		fireHide()
		fireAbsorb()
	}
	c.hide()
}

// finish releases the busy latch; a stopped runner keeps it so no further
// transition starts once the shell is quitting.
func (c *cellDivision) finish() {
	c.sealed.Store(false)
	if !c.stopped.Load() {
		c.busy.Store(false)
	}
	// The panel is sealed now (or the shell is stopping): only this transition
	// boundary may reveal the terminal bookmark after the liquid overlay.
	c.app.syncTerminalTab()
}

func (c *cellDivision) stop() {
	c.stopOnce.Do(func() {
		c.stopped.Store(true)
		close(c.stopCh)
	})
}

func (c *cellDivision) hide() {
	if hwnd := c.hwnd.Load(); hwnd != 0 {
		showWindow(hwnd, swHide)
	}
}

// uploadFirst hands the first frame to the window thread and waits for the
// actual UpdateLayeredWindow before showing the overlay or hiding the panel.
func (c *cellDivision) uploadFirst(frame []byte, bounds rect) bool {
	c.pending.Store(false)
	return c.publishSync(frame, bounds, 400*time.Millisecond)
}

// publishSync stores a frame and waits until the window thread has uploaded
// this generation (not merely an older one that happened to be in flight).
func (c *cellDivision) publishSync(frame []byte, bounds rect, timeout time.Duration) bool {
	ack := make(chan int64, 4)
	c.ackMu.Lock()
	c.ack = ack
	c.ackMu.Unlock()
	defer func() {
		c.ackMu.Lock()
		c.ack = nil
		c.ackMu.Unlock()
	}()
	want := c.publish(frame, bounds)
	if want == 0 {
		return false
	}
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	for {
		select {
		case got := <-ack:
			if got >= want {
				return !c.failed.Load()
			}
		case <-timer.C:
			return false
		}
	}
}

// publish stores a new frame and asks the window thread for one upload. If an
// upload is still queued, the newer pixels are already in c.frame and the
// queued message will pick them up; no second message is needed. It returns the
// generation the frame was stored under (0 when there is no window).
func (c *cellDivision) publish(frame []byte, bounds rect) int64 {
	gen := c.storeFrame(frame, bounds)
	hwnd := c.hwnd.Load()
	if hwnd == 0 {
		return 0
	}
	if c.pending.CompareAndSwap(false, true) {
		procPostMessageW.Call(hwnd, msgCellFrame, 0, 0)
	}
	return gen
}

func (c *cellDivision) storeFrame(frame []byte, bounds rect) int64 {
	c.mu.Lock()
	defer c.mu.Unlock()
	if cap(c.frame) < len(frame) {
		c.frame = make([]byte, len(frame))
	}
	c.frame = c.frame[:len(frame)]
	copy(c.frame, frame)
	c.frameW, c.frameH = int(bounds.W), int(bounds.H)
	c.frameX, c.frameY = bounds.X, bounds.Y
	c.frameGen++
	c.hasData = true
	return c.frameGen
}

// drawFrame runs on the window thread: copy the newest pixels into the cached
// DIB and hand them to UpdateLayeredWindow. The non-NULL pptSrc is mandatory
// (Windows 11 26H2 silently composites nothing with the documented NULL).
func (c *cellDivision) drawFrame() {
	hwnd := c.hwnd.Load()
	if hwnd == 0 {
		return
	}
	c.pending.Store(false)
	hdcScreen, _, _ := procGetDC.Call(0)
	if hdcScreen == 0 {
		c.fail()
		return
	}
	defer procReleaseDC.Call(0, hdcScreen)

	// Copy to the DIB under the frame lock: the runner reuses c.frame, so the
	// window thread must never read it without the lock. The copy is bounded
	// (a few hundred KB) and only delays the next raster by that much.
	c.mu.Lock()
	w, h := c.frameW, c.frameH
	x, y := c.frameX, c.frameY
	gen := c.frameGen
	if !c.hasData || w < 1 || h < 1 || len(c.frame) < w*h*4 {
		c.mu.Unlock()
		return
	}
	if !c.surface.ensure(hdcScreen, w, h) {
		c.mu.Unlock()
		c.fail()
		return
	}
	copyToPtr(c.surface.bits, c.frame[:w*h*4])
	c.mu.Unlock()

	ptDst := point32{X: x, Y: y}
	sz := size32{CX: int32(w), CY: int32(h)}
	ptSrc := point32{X: 0, Y: 0}
	blend := blendFunction{BlendOp: acSrcOver, SourceConstantAlpha: 255, AlphaFormat: acSrcAlpha}
	ret, _, _ := procUpdateLayeredWindow.Call(
		hwnd, hdcScreen,
		uintptr(unsafe.Pointer(&ptDst)), uintptr(unsafe.Pointer(&sz)),
		c.surface.hdcMem, uintptr(unsafe.Pointer(&ptSrc)), 0,
		uintptr(unsafe.Pointer(&blend)), ulwAlpha,
	)
	if ret == 0 {
		c.fail()
	}
	c.signalAck(gen)
}

func (c *cellDivision) fail() {
	c.failed.Store(true)
}

func (c *cellDivision) signalAck(gen int64) {
	c.ackMu.Lock()
	ack := c.ack
	c.ackMu.Unlock()
	if ack != nil {
		select {
		case ack <- gen:
		default:
		}
	}
}

// ensure allocates (or replaces) the compatible DC and the top-down DIB the
// frame is copied into. It runs only on the window thread.
func (s *cellSurface) ensure(hdcScreen uintptr, w, h int) bool {
	if s.bmp != 0 && s.w == w && s.h == h {
		return true
	}
	s.release()
	hdcMem, _, _ := procCreateCompatibleDC.Call(hdcScreen)
	if hdcMem == 0 {
		return false
	}
	bmi := bitmapInfo{Header: bitmapInfoHeader{
		BiSize:        uint32(unsafe.Sizeof(bitmapInfoHeader{})),
		BiWidth:       int32(w),
		BiHeight:      -int32(h), // top-down rows, matching the raster
		BiPlanes:      1,
		BiBitCount:    32,
		BiCompression: biRGB,
	}}
	var bits uintptr
	bmp, _, _ := procCreateDIBSection.Call(hdcMem, uintptr(unsafe.Pointer(&bmi)), dibRGBColors, uintptr(unsafe.Pointer(&bits)), 0, 0)
	if bmp == 0 || bits == 0 {
		procDeleteDC.Call(hdcMem)
		return false
	}
	prev, _, _ := procSelectObject.Call(hdcMem, bmp)
	s.hdcMem, s.bmp, s.prev, s.bits, s.w, s.h = hdcMem, bmp, prev, bits, w, h
	return true
}

func (s *cellSurface) release() {
	if s.hdcMem != 0 && s.bmp != 0 && s.prev != 0 {
		// A selected bitmap cannot be deleted; put the stock one back first.
		procSelectObject.Call(s.hdcMem, s.prev)
	}
	if s.bmp != 0 {
		procDeleteObject.Call(s.bmp)
	}
	if s.hdcMem != 0 {
		procDeleteDC.Call(s.hdcMem)
	}
	s.hdcMem, s.bmp, s.prev, s.bits, s.w, s.h = 0, 0, 0, 0, 0, 0
}

func (a *app) stopCellDivision() {
	if a.cell != nil {
		a.cell.stop()
	}
}
