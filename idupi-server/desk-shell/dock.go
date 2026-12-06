package main

import "math"

// Bubble docking and panel anchoring: a Go port of the phone's
// BubbleOverlayModel.kt (source of truth:
// app/src/main/java/com/idupi/app/data/phone/bubble/BubbleOverlayModel.kt).
//
// The phone model works in screen coordinates that start at 0. The desktop must
// work with a monitor WORK AREA that can have a negative origin (a secondary
// monitor at X=-1920) and a top offset (a taskbar at the top). Every function
// here therefore takes the whole work rect and returns absolute screen pixels.
//
// The type owns no timer, no window and no Win32 import, so the "idle long
// enough, not dragging, panel closed, not hovered" rule and the slide maths are
// exercised by unit tests without a screen.

const (
	// dockIdleMillis is how long the circle must rest untouched before it tucks
	// itself away (BubbleDock.IDLE_BEFORE_DOCK_MILLIS on the phone).
	dockIdleMillis = 2500

	// dockAnimationMillis is the duration of the slide into and out of the dock
	// (BubbleDock.ANIMATION_MILLIS).
	dockAnimationMillis = 250

	// dockPeekFraction is the share of the circle that stays on screen while
	// docked: the owner asked for half (the phone uses 0.55).
	dockPeekFraction = 0.5
)

// snapsLeft reports which vertical edge a bubble window left edge belongs to.
// It is the single predicate behind snapping, docking and undocking, so a dock
// always returns to the edge it left.
func snapsLeft(x, size int32, work rect) bool {
	inner := work.W - size
	if inner < 0 {
		inner = 0
	}
	return x-work.X <= inner/2
}

// snappedBubbleRect clamps a released bubble into its work area and pins its x
// to the nearest vertical edge, keeping the dragged height. The phone applies
// the same snap on release (BubbleOverlayPosition.snapped), before it starts
// the idle clock.
func snappedBubbleRect(r rect, work rect) rect {
	r = clampRect(r, work)
	if !r.valid() || work.W <= 0 {
		return r
	}
	if snapsLeft(r.X, r.W, work) {
		r.X = work.X
	} else {
		r.X = work.X + work.W - r.W
	}
	return r
}

// dockedBubbleX is the x of a docked circle: peekFraction of the circle stays
// on screen and the rest slides past the edge it is snapped to. Left edge ->
// negative x; right edge -> `x + size` past the work area. The window is a
// layered popup, so the window manager accepts both.
func dockedBubbleX(x, size int32, work rect, peekFraction float64) int32 {
	peek := int32(math.Round(float64(size) * clamp01(peekFraction)))
	hidden := size - peek
	if hidden < 0 {
		hidden = 0
	}
	if snapsLeft(x, size, work) {
		return work.X - hidden
	}
	return work.X + work.W - peek
}

// undockedBubbleX is the fully visible snapped x for a (docked or any) x: the
// undock springs back to the same edge, so a left dock returns the work-area
// left edge and a right dock its right edge minus the size.
func undockedBubbleX(x, size int32, work rect) int32 {
	if snapsLeft(x, size, work) {
		return work.X
	}
	inner := work.W - size
	if inner < 0 {
		inner = 0
	}
	return work.X + inner
}

// shouldDock is the phone's idle rule plus the desktop's hover input: the
// circle docks only when it is not being dragged, the panel is closed, the
// pointer is not over it and it has rested for dockIdleMillis. A pending
// approval does not appear here on purpose: a badge never prevents docking.
func shouldDock(nowMillis, lastTouchMillis int64, dragging, panelOpen, hover bool) bool {
	return !dragging && !panelOpen && !hover && nowMillis-lastTouchMillis >= dockIdleMillis
}

// dockSlideX eases the window x from one edge position to the other. Docking
// decelerates (Android's DecelerateInterpolator); undocking springs with a
// small overshoot (OvershootInterpolator(1.4)) so the circle settles instead of
// stopping dead, matching animateDock on the phone.
func dockSlideX(from, to int32, progress float64, spring bool) int32 {
	t := clamp01(progress)
	var eased float64
	if spring {
		const tension = 1.4
		p := t - 1
		eased = p*p*((tension+1)*p+tension) + 1
	} else {
		eased = 1 - (1-t)*(1-t)
	}
	return from + int32(math.Round(float64(to-from)*eased))
}

// dockedDecorationsRight reports whether a docked circle is tucked into the
// right edge. The visible half is then the left one, so the badge and the other
// corner marks must move there (badgeGravity/updateBadgePlacement on the phone).
func dockedDecorationsRight(x, size int32, work rect) bool {
	return !snapsLeft(x, size, work)
}

// anchoredPanelRect places the floating panel next to the bubble, never over
// it. The phone encloses the bubble inside the expanded window because the
// bubble becomes the window; on the desktop the circle stays visible, so the
// panel has to step aside.
//
// Horizontally it opens on the side away from the nearest edge: a right-half
// bubble puts the panel's right edge at bubble.left-gap, a left-half bubble its
// left edge at bubble.right+gap. Vertically it interpolates from top-aligned to
// bottom-aligned (like the phone) and clamps into the work area with the given
// margin. When the panel does not fit beside the bubble, it goes below or above
// it, still leaving the gap. The returned rect never intersects the bubble
// unless the panel is larger than the free space itself.
func anchoredPanelRect(bubble rect, panelW, panelH int32, work rect, margin, gap int32) (int32, int32) {
	if panelW < 1 {
		panelW = 1
	}
	if panelH < 1 {
		panelH = 1
	}
	if margin < 0 {
		margin = 0
	}
	if gap < 0 {
		gap = 0
	}

	maxLeft := work.X + work.W - panelW - margin
	if maxLeft < work.X {
		maxLeft = work.X
	}
	minLeft := work.X + margin
	if minLeft > maxLeft {
		minLeft = maxLeft
	}
	maxTop := work.Y + work.H - panelH - margin
	if maxTop < work.Y {
		maxTop = work.Y
	}
	minTop := work.Y + margin
	if minTop > maxTop {
		minTop = maxTop
	}

	leftHalf := snapsLeft(bubble.X, bubble.W, work)
	y := anchoredPanelY(bubble, panelH, work, minTop, maxTop)

	// Preferred side: away from the nearest vertical edge. "Beside" only
	// counts when the whole panel fits, margin included.
	var besideX int32
	var beside bool
	if leftHalf {
		besideX = bubble.X + bubble.W + gap
		beside = besideX <= maxLeft
	} else {
		besideX = bubble.X - gap - panelW
		beside = besideX >= minLeft
	}
	if beside {
		return clampInt32(besideX, minLeft, maxLeft), y
	}

	// No room beside: place it below or above, whichever side the bubble is
	// not sitting on, and whose full height fits.
	belowY := bubble.Y + bubble.H + gap
	aboveY := bubble.Y - gap - panelH
	fitsBelow := belowY <= maxTop
	fitsAbove := aboveY >= minTop
	belowFirst := bubble.Y+bubble.H/2 <= work.Y+work.H/2
	var stackedY int32
	switch {
	case fitsBelow && (belowFirst || !fitsAbove):
		stackedY = belowY
	case fitsAbove:
		stackedY = aboveY
	case fitsBelow:
		stackedY = belowY
	default:
		// Neither stacking direction fits (a very small work area). Try the
		// opposite horizontal side before falling back to a clamped edge.
		var altX int32
		var altFits bool
		if leftHalf {
			altX = bubble.X - gap - panelW
			altFits = altX >= minLeft
		} else {
			altX = bubble.X + bubble.W + gap
			altFits = altX <= maxLeft
		}
		if altFits {
			return clampInt32(altX, minLeft, maxLeft), y
		}
		// No side has room: try the work-area extremes so even a narrow
		// screen keeps the bubble clear whenever a free band exists.
		x := clampInt32(panelBesideX(bubble, panelW, leftHalf, minLeft, maxLeft), minLeft, maxLeft)
		for _, candidate := range [][2]int32{{x, maxTop}, {x, minTop}, {minLeft, y}, {maxLeft, y}} {
			if !rectsOverlap(rect{X: candidate[0], Y: candidate[1], W: panelW, H: panelH}, bubble) {
				return candidate[0], candidate[1]
			}
		}
		return x, y
	}
	return clampInt32(panelBesideX(bubble, panelW, leftHalf, minLeft, maxLeft), minLeft, maxLeft), stackedY
}

// anchoredPanelY interpolates the panel top from the bubble top to its bottom
// while the bubble scrolls through the work area, exactly like the phone, then
// clamps to the usable band.
func anchoredPanelY(bubble rect, panelH int32, work rect, minTop, maxTop int32) int32 {
	maxBubbleY := work.H - bubble.H
	if maxBubbleY < 1 {
		maxBubbleY = 1
	}
	ratio := clamp01(float64(bubble.Y-work.Y) / float64(maxBubbleY))
	rawY := bubble.Y + int32(math.Round(float64(bubble.H-panelH)*ratio))
	return clampInt32(rawY, minTop, maxTop)
}

// panelBesideX aligns a below/above panel with the bubble's edge away from the
// nearest screen edge, so the stack stays on the same side as the bubble.
func panelBesideX(bubble rect, panelW int32, leftHalf bool, minLeft, maxLeft int32) int32 {
	var x int32
	if leftHalf {
		x = bubble.X
	} else {
		x = bubble.X + bubble.W - panelW
	}
	return clampInt32(x, minLeft, maxLeft)
}

// rectsOverlap reports whether two screen rectangles intersect. Invalid rects
// never intersect anything.
func rectsOverlap(a, b rect) bool {
	if !a.valid() || !b.valid() {
		return false
	}
	return a.X < b.X+b.W && b.X < a.X+a.W && a.Y < b.Y+b.H && b.Y < a.Y+a.H
}

func clampInt32(v, lo, hi int32) int32 {
	if v < lo {
		return lo
	}
	if v > hi {
		return hi
	}
	return v
}
