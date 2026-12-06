package main

import "testing"

// The desk bubble's window maths, mirroring the cases pinned by the phone's
// BubbleOverlayModelTest.kt: snap, dock/undock, the idle rule and the anchored
// panel. Coordinates are absolute work-area pixels, so the multi-monitor cases
// carry a negative origin.

func TestDockedCircleHangsOffItsEdgeByThePeekFraction(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	// Half of a 60 px circle (30 px) stays visible, 30 px run off the edge.
	if got := dockedBubbleX(0, size, work, dockPeekFraction); got != -30 {
		t.Errorf("left dock = %d, want -30", got)
	}
	if got := dockedBubbleX(work.W-size, size, work, dockPeekFraction); got != work.W-30 {
		t.Errorf("right dock = %d, want %d", got, work.W-30)
	}
}

func TestDockKeepsHalfTheCircleVisible(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	left := dockedBubbleX(0, size, work, dockPeekFraction)
	right := dockedBubbleX(work.W-size, size, work, dockPeekFraction)
	visibleLeft := 0 - left
	visibleRight := work.W - right
	if visibleLeft != size/2 || visibleRight != size/2 {
		t.Fatalf("visible left=%d right=%d, want %d each", visibleLeft, visibleRight, size/2)
	}
	if visibleLeft <= 0 || visibleRight <= 0 {
		t.Error("a docked target must stay hittable")
	}
}

func TestDockedCircleSitsCloserToItsEdgeThanTheSnappedPosition(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	left := snappedBubbleRect(rect{X: 20, Y: 500, W: size, H: size}, work)
	right := snappedBubbleRect(rect{X: 1800, Y: 500, W: size, H: size}, work)
	if got := dockedBubbleX(left.X, size, work, dockPeekFraction); got >= left.X {
		t.Errorf("left dock %d is not closer to the edge than %d", got, left.X)
	}
	if got := dockedBubbleX(right.X, size, work, dockPeekFraction); got <= right.X {
		t.Errorf("right dock %d is not closer to the edge than %d", got, right.X)
	}
}

func TestUndockReturnsTheFullyVisibleSnappedPosition(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	dockLeft := dockedBubbleX(0, size, work, dockPeekFraction)
	dockRight := dockedBubbleX(work.W-size, size, work, dockPeekFraction)
	if got := undockedBubbleX(dockLeft, size, work); got != 0 {
		t.Errorf("left undock = %d, want 0", got)
	}
	if got := undockedBubbleX(dockRight, size, work); got != work.W-size {
		t.Errorf("right undock = %d, want %d", got, work.W-size)
	}
	// Undocking is idempotent: an already visible bubble snaps to itself.
	if got := undockedBubbleX(0, size, work); got != 0 {
		t.Errorf("left visible undock = %d", got)
	}
	if got := undockedBubbleX(work.W-size, size, work); got != work.W-size {
		t.Errorf("right visible undock = %d", got)
	}
}

func TestTheDockWaitsForTheIdleWindow(t *testing.T) {
	if dockIdleMillis != 2500 {
		t.Errorf("dockIdleMillis = %d, want 2500", dockIdleMillis)
	}
	if dockAnimationMillis != 250 {
		t.Errorf("dockAnimationMillis = %d, want 250", dockAnimationMillis)
	}
	if !shouldDock(3_500, 1_000, false, false, false) {
		t.Error("idle with the circle resting should dock")
	}
	if shouldDock(2_000, 1_000, false, false, false) {
		t.Error("a fresh touch must not dock")
	}
	if shouldDock(9_000, 1_000, true, false, false) {
		t.Error("a dragging pointer must not dock")
	}
	if shouldDock(9_000, 1_000, false, true, false) {
		t.Error("the expanded panel must not dock")
	}
	if shouldDock(9_000, 1_000, false, false, true) {
		t.Error("hovering the circle must not dock")
	}
	// Exactly at the threshold the idle rule is already satisfied.
	if !shouldDock(3_500, 1_000, false, false, false) {
		t.Error("the threshold itself should dock")
	}
}

func TestReleaseSnapsToTheNearestVerticalEdgeAndClampsHeight(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	cases := []struct {
		name string
		in   rect
		want rect
	}{
		{"left half", rect{X: 20, Y: 500, W: size, H: size}, rect{X: 0, Y: 500, W: size, H: size}},
		{"right half", rect{X: 1800, Y: 500, W: size, H: size}, rect{X: 1860, Y: 500, W: size, H: size}},
		{"past the left edge", rect{X: -50, Y: 500, W: size, H: size}, rect{X: 0, Y: 500, W: size, H: size}},
		{"past the bottom", rect{X: 20, Y: 2000, W: size, H: size}, rect{X: 0, Y: 980, W: size, H: size}},
	}
	for _, tc := range cases {
		if got := snappedBubbleRect(tc.in, work); got != tc.want {
			t.Errorf("%s: snap = %+v, want %+v", tc.name, got, tc.want)
		}
	}
}

func TestDockUsesTheWorkAreaOfItsOwnMonitor(t *testing.T) {
	// A secondary monitor to the LEFT of the primary: negative origin.
	left := rect{X: -1920, Y: 0, W: 1920, H: 1040}
	const size = 60
	snappedLeft := snappedBubbleRect(rect{X: -1900, Y: 300, W: size, H: size}, left)
	if snappedLeft.X != -1920 {
		t.Errorf("snap on the left monitor = %d, want -1920", snappedLeft.X)
	}
	if got := dockedBubbleX(-1920, size, left, dockPeekFraction); got != -1950 {
		t.Errorf("left-monitor left dock = %d, want -1950", got)
	}
	if got := dockedBubbleX(-1920+1920-size, size, left, dockPeekFraction); got != -30 {
		t.Errorf("left-monitor right dock = %d, want -30", got)
	}
	if got := undockedBubbleX(-1950, size, left); got != -1920 {
		t.Errorf("left-monitor undock = %d, want -1920", got)
	}
	if got := undockedBubbleX(-30, size, left); got != -1920+1920-size {
		t.Errorf("left-monitor right undock = %d", got)
	}
}

func TestAnchoredPanelOpensAtTheBubbleCornerOnEverySide(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1080, H: 2200}
	const panelW, panelH, margin = 640, 880, 12
	const size = 112 // the phone's case, kept so the port is checked against it

	// Top-left bubble -> opens rightward and downward from the top-left corner.
	if x, y := anchoredPanelRect(rect{X: 0, Y: 60, W: size, H: size}, panelW, panelH, work, margin); x != margin || y > 60 || y+panelH < 60+size {
		t.Errorf("top-left = (%d,%d)", x, y)
	}
	// Top-right bubble -> opens leftward and downward.
	if x, y := anchoredPanelRect(rect{X: 1080 - size, Y: 60, W: size, H: size}, panelW, panelH, work, margin); x != 1080-panelW-margin || y > 60 || y+panelH < 60+size {
		t.Errorf("top-right = (%d,%d)", x, y)
	}
	// Bottom-left bubble -> opens rightward and upward.
	if x, y := anchoredPanelRect(rect{X: 0, Y: 2200 - size, W: size, H: size}, panelW, panelH, work, margin); x != margin || y != 2200-panelH-margin {
		t.Errorf("bottom-left = (%d,%d)", x, y)
	}
	// Bottom-right bubble -> opens leftward and upward.
	if x, y := anchoredPanelRect(rect{X: 1080 - size, Y: 2200 - size, W: size, H: size}, panelW, panelH, work, margin); x != 1080-panelW-margin || y != 2200-panelH-margin {
		t.Errorf("bottom-right = (%d,%d)", x, y)
	}
}

func TestAnchoredPanelVerticalInterpolationKeepsTheBubbleEnclosed(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const panelW, panelH = 460, 720
	const size = 60
	for _, y := range []int32{0, 100, 400, 700, 900, 980} {
		bubble := rect{X: 100, Y: y, W: size, H: size}
		_, top := anchoredPanelRect(bubble, panelW, panelH, work, 12)
		// The bubble stays enclosed or adjacent; only the 12 px work-area
		// margin may win at the very top and bottom.
		if top > y+12 || top+panelH+12 < y+size {
			t.Errorf("bubble y=%d panel top=%d does not cover it", y, top)
		}
	}
	// It moves down monotonically with the bubble.
	_, low := anchoredPanelRect(rect{X: 100, Y: 100, W: size, H: size}, panelW, panelH, work, 12)
	_, high := anchoredPanelRect(rect{X: 100, Y: 900, W: size, H: size}, panelW, panelH, work, 12)
	if high <= low {
		t.Errorf("panel top should follow the bubble: %d then %d", low, high)
	}
}

func TestAnchoredPanelOnANegativeOriginMonitor(t *testing.T) {
	work := rect{X: -1920, Y: 0, W: 1920, H: 1040}
	const panelW, panelH, margin = 460, 720, 12
	const size = 60
	// Left half of the secondary monitor: the panel starts at the bubble.
	x, y := anchoredPanelRect(rect{X: -1820, Y: 300, W: size, H: size}, panelW, panelH, work, margin)
	if x != -1820 {
		t.Errorf("secondary x = %d, want -1820", x)
	}
	if x < work.X+margin || x+panelW > work.X+work.W {
		t.Errorf("secondary panel %d escapes the work area", x)
	}
	if y < work.Y+margin || y+panelH > work.Y+work.H-margin {
		t.Errorf("secondary panel y = %d escapes the work area", y)
	}
	// Right half: it clings to the monitor's right edge minus the margin.
	x, _ = anchoredPanelRect(rect{X: -60, Y: 300, W: size, H: size}, panelW, panelH, work, margin)
	if want := work.X + work.W - panelW - margin; x != want {
		t.Errorf("secondary right x = %d, want %d", x, want)
	}
}

func TestAnchoredPanelNeverExceedsASmallWorkArea(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 400, H: 500}
	x, y := anchoredPanelRect(rect{X: 0, Y: 0, W: 60, H: 60}, 640, 880, work, 12)
	if x != 0 || y != 0 {
		t.Errorf("oversized panel = (%d,%d), want (0,0)", x, y)
	}
}

func TestDockSlideEasesAndSprings(t *testing.T) {
	if got := dockSlideX(-30, 0, 0, false); got != -30 {
		t.Errorf("slide start = %d", got)
	}
	if got := dockSlideX(-30, 0, 1, false); got != 0 {
		t.Errorf("slide end = %d", got)
	}
	// Decelerating: past the halfway point in time, past halfway in space.
	if got := dockSlideX(0, 100, 0.5, false); got != 75 {
		t.Errorf("decelerate midpoint = %d, want 75", got)
	}
	previous := int32(-1000)
	for i := 0; i <= 20; i++ {
		got := dockSlideX(0, 100, float64(i)/20, false)
		if got < previous {
			t.Fatalf("decelerate went backwards: %d after %d", got, previous)
		}
		previous = got
	}
	// The spring overshoots the target and settles on it.
	overshot := false
	for i := 0; i <= 100; i++ {
		if got := dockSlideX(0, 100, float64(i)/100, true); got > 100 {
			overshot = true
		}
	}
	if !overshot {
		t.Error("the undock spring never overshoots")
	}
	if got := dockSlideX(-30, 0, 1, true); got != 0 {
		t.Errorf("spring end = %d", got)
	}
}

func TestDockedDecorationsMoveToTheVisibleHalf(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	const size = 60
	left := dockedBubbleX(0, size, work, dockPeekFraction)
	right := dockedBubbleX(work.W-size, size, work, dockPeekFraction)
	if dockedDecorationsRight(left, size, work) {
		t.Error("a left dock keeps the marks on the right")
	}
	if !dockedDecorationsRight(right, size, work) {
		t.Error("a right dock must mirror the marks to the left")
	}
	if dockedDecorationsRight(0, size, work) {
		t.Error("an undocked bubble keeps the marks on the right")
	}
}
