package main

// Pure geometry for the panel's maximize state. Everything is expressed in
// absolute physical screen pixels; no Win32 call or live window state leaks
// into this file, so multi-monitor and negative-origin cases stay unit-testable.

// panelDockGeometry is the native state behind the page's maximize message.
// restoreRect always describes the non-maximized layout, so restore returns the
// layout the owner last saw.
type panelDockGeometry struct {
	maximized   bool
	restoreRect rect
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
