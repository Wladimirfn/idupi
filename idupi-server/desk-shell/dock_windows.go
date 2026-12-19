//go:build windows

package main

import (
	"sync"
	"time"
)

// The bubble's dock runtime: the idle clock, the 250 ms slide and the badge's
// visible-side flag. The pure decision and geometry live in dock.go; this file
// only owns the timer and the window moves.
//
// Threading: WM_LBUTTON*/WM_MOUSEMOVE/WM_TIMER all arrive on the bubble window
// thread, so normally one goroutine owns this state. showPanel (a second
// instance, the tray or the hotkey) may ask to undock from another goroutine,
// and the animator reads the badge side from its own goroutine, so every field
// is guarded by mu. SetWindowPos itself is safe from any thread.
const (
	bubbleTimerID        = 1
	bubbleSlideMillis    = 16
	bubbleDockPollMillis = 250
)

type dockRuntime struct {
	mu sync.Mutex

	lastTouch time.Time
	dragging  bool

	docked bool // tucked into an edge (or sliding towards it)
	right  bool // the badge and corner marks belong on the left half
	work   rect // work area of the monitor the dock belongs to

	animActive       bool
	animFrom, animTo int32
	animY            int32
	animStart        time.Time
	animSpring       bool
	animTargetDocked bool
}

// markBubbleActivity restarts the idle clock. Called on hover, press, release
// and panel show/hide, so a circle the owner just touched never docks under the
// pointer and a panel close starts a fresh 2.5 s window.
func (a *app) markBubbleActivity() {
	a.dock.mu.Lock()
	a.dock.lastTouch = time.Now()
	a.dock.mu.Unlock()
}

func (a *app) setDockDragging(v bool) {
	a.dock.mu.Lock()
	a.dock.dragging = v
	a.dock.mu.Unlock()
}

// bubbleDocked reports whether the circle is tucked (or sliding) into an edge.
func (a *app) bubbleDocked() bool {
	a.dock.mu.Lock()
	defer a.dock.mu.Unlock()
	return a.dock.docked
}

// bubbleDockRight feeds the renderer: true while the circle is docked on the
// right edge, when only its left half is visible and the marks must follow.
func (a *app) bubbleDockRight() bool {
	a.dock.mu.Lock()
	defer a.dock.mu.Unlock()
	return a.dock.docked && a.dock.right
}

// bubbleMonitorWorkArea returns the work area of the monitor holding the
// bubble, falling back to the primary one if Win32 reports nothing.
func (a *app) bubbleMonitorWorkArea() rect {
	r := windowRectOf(a.bubbleHWND.Load())
	if !r.valid() {
		return primaryWorkArea()
	}
	work := workAreaFor(point32{X: r.X + r.W/2, Y: r.Y + r.H/2})
	if work.W <= 0 || work.H <= 0 {
		return primaryWorkArea()
	}
	return work
}

// beginDockSlide starts the 250 ms slide towards the docked or the fully
// visible position. The badge side flips at the start of the slide, exactly
// when the phone calls updateBadgePlacement() from dock()/undock().
func (a *app) beginDockSlide(hwnd uintptr, dockTarget bool) {
	if hwnd == 0 {
		return
	}
	size := int32(a.bubbleSize.Load())
	if size < 8 {
		return
	}

	a.dock.mu.Lock()
	r := windowRectOf(hwnd)
	if !r.valid() {
		a.dock.mu.Unlock()
		return
	}
	if a.dock.animActive && a.dock.animTargetDocked == dockTarget {
		a.dock.mu.Unlock()
		return
	}
	work := a.dock.work
	if dockTarget || work.W <= 0 || work.H <= 0 {
		work = a.bubbleMonitorWorkArea()
	}
	var targetX int32
	if dockTarget {
		targetX = dockedBubbleX(r.X, size, work, dockPeekFraction)
		a.dock.docked = true
		a.dock.right = dockedDecorationsRight(r.X, size, work)
		a.dock.work = work
	} else {
		targetX = undockedBubbleX(r.X, size, work)
		a.dock.docked = false
		a.dock.right = false
	}
	a.dock.animActive = true
	a.dock.animFrom = r.X
	a.dock.animTo = targetX
	a.dock.animY = r.Y
	a.dock.animStart = time.Now()
	a.dock.animSpring = !dockTarget
	a.dock.animTargetDocked = dockTarget
	a.dock.mu.Unlock()

	procSetTimer.Call(hwnd, bubbleTimerID, bubbleSlideMillis, 0)
	a.requestRedraw()
}

// undockNow cancels any slide and puts the circle fully back on its edge. The
// panel calls it before it opens, matching the phone's "expanding undocks
// first": a panel must never anchor itself to a half-hidden bubble. The window
// move happens under the dock lock, so a slide frame from the window thread can
// never write the docked x after this call.
func (a *app) undockNow() {
	hwnd := a.bubbleHWND.Load()
	size := int32(a.bubbleSize.Load())
	if hwnd == 0 || size < 8 {
		return
	}
	a.dock.mu.Lock()
	r := windowRectOf(hwnd)
	if !r.valid() {
		a.dock.mu.Unlock()
		return
	}
	if !a.dock.docked && !a.dock.animActive {
		a.dock.mu.Unlock()
		return
	}
	work := a.dock.work
	if work.W <= 0 || work.H <= 0 {
		work = a.bubbleMonitorWorkArea()
	}
	x := undockedBubbleX(r.X, size, work)
	a.dock.animActive = false
	a.dock.docked = false
	a.dock.right = false
	setWindowPos(hwnd, 0, rect{X: x, Y: r.Y, W: size, H: size}, swpNoSize|swpNoZOrder|swpNoActivate)
	a.dock.mu.Unlock()

	procSetTimer.Call(hwnd, bubbleTimerID, bubbleDockPollMillis, 0)
	a.requestRedraw()
	a.anchorPanelIfVisible()
}

// bubblePersistRect is the rect saved to disk: the circle's resting position
// without the dock offset, so a restart never restores a half-hidden bubble.
func (a *app) bubblePersistRect() rect {
	r := windowRectOf(a.bubbleHWND.Load())
	if !r.valid() {
		return r
	}
	size := int32(a.bubbleSize.Load())
	a.dock.mu.Lock()
	offset := a.dock.docked || a.dock.animActive
	work := a.dock.work
	a.dock.mu.Unlock()
	if offset {
		if work.W <= 0 || work.H <= 0 {
			work = a.bubbleMonitorWorkArea()
		}
		r.X = undockedBubbleX(r.X, size, work)
	}
	r.W, r.H = size, size
	return r
}

// panelOpenNow is read by the idle rule and the liquid target. The panel
// pointer is set once at startup, before the bubble exists. A closing
// transition still counts as open: the window is already hidden behind the
// blob, but the bubble's water must stay drained until the merge lands.
func (a *app) panelOpenNow() bool {
	p := a.panel
	if p != nil && p.visibleNow() {
		return true
	}
	return a.cell != nil && a.cell.sealed.Load()
}

// tickDock runs on the bubble window's WM_TIMER: it advances one slide frame,
// or, when resting, checks the 2.5 s idle rule and starts the dock.
func (a *app) tickDock(hwnd uintptr) {
	if hwnd == 0 {
		return
	}
	// The agent pointer hides itself after a few idle seconds (enforced in
	// applyAgentPointer); the 250 ms dock poll is the clock for it.
	a.applyAgentPointer()
	now := time.Now()
	size := int32(a.bubbleSize.Load())

	a.dock.mu.Lock()
	if a.dock.animActive {
		from, to := a.dock.animFrom, a.dock.animTo
		y := a.dock.animY
		elapsed := now.Sub(a.dock.animStart).Seconds() * 1000
		progress := elapsed / float64(dockAnimationMillis)
		spring := a.dock.animSpring
		done := progress >= 1
		x := from
		if done {
			a.dock.animActive = false
			x = to
		} else {
			x = dockSlideX(from, to, progress, spring)
		}
		// The write stays under the lock: undockNow from another thread must
		// either win the lock before this frame (and cancel it) or after it.
		setWindowPos(hwnd, 0, rect{X: x, Y: y, W: size, H: size}, swpNoSize|swpNoZOrder|swpNoActivate)
		a.dock.mu.Unlock()

		if done {
			procSetTimer.Call(hwnd, bubbleTimerID, bubbleDockPollMillis, 0)
		}
		a.anchorPanelIfVisible()
		return
	}
	docked := a.dock.docked
	lastTouch := a.dock.lastTouch
	dragging := a.dock.dragging
	a.dock.mu.Unlock()

	if docked || a.quitting.Load() {
		return
	}
	if lastTouch.IsZero() {
		a.markBubbleActivity()
		return
	}
	if shouldDock(now.UnixMilli(), lastTouch.UnixMilli(), dragging, a.panelOpenNow(), a.getHover()) {
		a.beginDockSlide(hwnd, true)
	}
}

// pressBubble handles the press-time slide rule: an in-flight UNDOCK lands
// fully visible at once, so a press can never leave the circle half-hidden and
// no slide frame can fight the drag that follows. An in-flight DOCK is left to
// the caller's undock, which reverses it smoothly from the current x.
func (a *app) pressBubble(hwnd uintptr) {
	if hwnd == 0 {
		return
	}
	size := int32(a.bubbleSize.Load())
	a.dock.mu.Lock()
	if a.dock.animActive && !a.dock.animTargetDocked {
		x, y := a.dock.animTo, a.dock.animY
		a.dock.animActive = false
		setWindowPos(hwnd, 0, rect{X: x, Y: y, W: size, H: size}, swpNoSize|swpNoZOrder|swpNoActivate)
		a.dock.mu.Unlock()
		procSetTimer.Call(hwnd, bubbleTimerID, bubbleDockPollMillis, 0)
		a.requestRedraw()
		return
	}
	a.dock.mu.Unlock()
}

// snapBubbleToEdge pins a released circle to its monitor's nearest vertical
// edge, sloshes the water in the impact direction and saves the resting place.
func (a *app) snapBubbleToEdge(hwnd uintptr) {
	if hwnd == 0 {
		return
	}
	a.dock.mu.Lock()
	r := windowRectOf(hwnd)
	if !r.valid() {
		a.dock.mu.Unlock()
		return
	}
	work := a.bubbleMonitorWorkArea()
	snapped := snappedBubbleRect(r, work)
	moved := snapped != r
	if moved {
		// Serialized with the dock slide and undockNow.
		setWindowPos(hwnd, 0, snapped, swpNoSize|swpNoZOrder|swpNoActivate)
	}
	a.dock.mu.Unlock()

	if moved {
		a.anchorPanelIfVisible()
	}
	if sprite := a.sprite.Load(); sprite != nil {
		direction := 1.0
		if snapsLeft(snapped.X, snapped.W, work) {
			direction = -1
		}
		sprite.snapImpact(direction)
	}
	a.persistBubbleRect()
}

// resetDockForDisplay drops any dock state before the bubble is re-clamped into
// a new display layout; a dock is measured against the old work area.
func (a *app) resetDockForDisplay() {
	a.dock.mu.Lock()
	a.dock.animActive = false
	a.dock.docked = false
	a.dock.right = false
	a.dock.work = rect{}
	a.dock.mu.Unlock()
	if hwnd := a.bubbleHWND.Load(); hwnd != 0 {
		procSetTimer.Call(hwnd, bubbleTimerID, bubbleDockPollMillis, 0)
	}
}

// startDockTimer arms the idle poll once the bubble window exists.
func (a *app) startDockTimer(hwnd uintptr) {
	a.markBubbleActivity()
	if hwnd != 0 {
		procSetTimer.Call(hwnd, bubbleTimerID, bubbleDockPollMillis, 0)
	}
}

func (a *app) stopDockTimer(hwnd uintptr) {
	if hwnd != 0 {
		procKillTimer.Call(hwnd, bubbleTimerID)
	}
}
