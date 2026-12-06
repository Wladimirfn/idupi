package main

// Pure geometry for the native terminal tab, its drawer and panel maximize.
// Everything is expressed in absolute physical screen pixels; logical sizes are
// scaled explicitly by the panel DPI. No Win32 call or live window state leaks
// into this file, so multi-monitor and negative-origin cases stay unit-testable.

const (
	terminalTabLogicalW       int32 = 22
	terminalTabLogicalH       int32 = 64
	terminalTabHeaderLogical  int32 = 150
	terminalTabMarginLogical  int32 = 12
	terminalDrawerLogicalWide int32 = 260
)

func terminalLogicalScale(dpi uint32, logical int32) int32 {
	if dpi == 0 {
		dpi = 96
	}
	return int32(float64(logical)*float64(dpi)/96.0 + 0.5)
}

// terminalTabRect glues the tab to the panel edge away from the bubble. A panel
// left of its bubble uses the left edge; a panel on the bubble's right mirrors
// to the right edge. Its centre sits one third down the panel, with a floor
// below the native page's header/tabs. If the outer tab would leave the work
// area (normally while maximized), it moves inside that same panel edge.
func terminalTabRect(panel rect, panelOnBubbleRight bool, work rect, dpi uint32) (rect, bool) {
	w := terminalLogicalScale(dpi, terminalTabLogicalW)
	h := terminalLogicalScale(dpi, terminalTabLogicalH)
	y := panel.Y + panel.H/3 - h/2
	minY := panel.Y + terminalLogicalScale(dpi, terminalTabHeaderLogical)
	maxY := panel.Y + panel.H - h - terminalLogicalScale(dpi, terminalTabMarginLogical)
	if minY > maxY {
		minY = maxY
	}
	y = clampInt32(y, minY, maxY)

	inside := false
	var x int32
	if panelOnBubbleRight {
		x = panel.X + panel.W
		if work.W > 0 && x+w > work.X+work.W {
			x = panel.X + panel.W - w
			inside = true
		}
	} else {
		x = panel.X - w
		if work.W > 0 && x < work.X {
			x = panel.X
			inside = true
		}
	}
	return rect{X: x, Y: y, W: w, H: h}, inside
}

// panelDockGeometry is the native state behind the web drawer/maximize
// messages. restoreRect always describes the non-maximized layout, including
// whether its drawer is expanded, so toggling the drawer while maximized still
// restores the layout the owner expects.
type panelDockGeometry struct {
	drawerOpen    bool
	drawerClosedW int32
	maximized     bool
	restoreRect   rect
}

// panelRectWithWidth resizes only the outer horizontal edge. The inner edge is
// preserved whenever space remains; when the work area clamps the growth, the
// width shrinks instead of moving that inner edge. Shrinking uses the saved
// pre-drawer width and therefore returns to the original rect after a clamp.
func panelRectWithWidth(current rect, targetW int32, panelOnBubbleRight bool, work rect) rect {
	if targetW < 1 {
		targetW = 1
	}
	if work.W > 0 && targetW > work.W {
		targetW = work.W
	}
	if panelOnBubbleRight {
		left := current.X
		if work.W > 0 {
			left = clampInt32(left, work.X, work.X+work.W-1)
			if available := work.X + work.W - left; targetW > available {
				targetW = available
			}
		}
		current.X = left
	} else {
		right := current.X + current.W
		if work.W > 0 {
			right = clampInt32(right, work.X+1, work.X+work.W)
			if available := right - work.X; targetW > available {
				targetW = available
			}
		}
		current.X = right - targetW
	}
	current.W = targetW
	return current
}

// setDrawer opens or closes the terminal drawer by the DPI-scaled 260 logical
// pixels. While maximized the live rect stays on the work area and the same
// operation is applied to restoreRect instead.
func (g *panelDockGeometry) setDrawer(open bool, current rect, panelOnBubbleRight bool, work rect, dpi uint32) rect {
	if g.drawerOpen == open {
		return current
	}
	delta := terminalLogicalScale(dpi, terminalDrawerLogicalWide)
	base := current
	if g.maximized {
		base = g.restoreRect
	}
	if open {
		g.drawerClosedW = base.W
		next := panelRectWithWidth(base, base.W+delta, panelOnBubbleRight, work)
		g.drawerOpen = true
		if g.maximized {
			g.restoreRect = next
			return current
		}
		return next
	}

	targetW := g.drawerClosedW
	if targetW <= 0 {
		targetW = base.W - delta
	}
	next := panelRectWithWidth(base, targetW, panelOnBubbleRight, work)
	g.drawerOpen = false
	if g.maximized {
		g.restoreRect = next
		return current
	}
	return next
}

// toggleMaximize fills the panel monitor's work area and restores the exact
// previous layout (clamped only if that monitor/work area changed).
func (g *panelDockGeometry) toggleMaximize(current, work rect) rect {
	if g.maximized {
		g.maximized = false
		return clampRect(g.restoreRect, work)
	}
	if work.W <= 0 || work.H <= 0 {
		return current
	}
	g.restoreRect = current
	g.maximized = true
	return work
}

// anchorRect keeps a maximized panel maximized across bubble/display
// re-anchors. A normal panel uses the newly computed anchor unchanged.
func (g *panelDockGeometry) anchorRect(candidate, work rect) rect {
	if g.maximized && work.W > 0 && work.H > 0 {
		return work
	}
	return candidate
}
