package main

// Pure monitor placement model. The Win32 binding only supplies the facts
// (device name, primary flag, work rect and effective DPI); every decision
// here is testable without a display, including negative virtual-desktop
// coordinates and mixed DPI monitors.

// bubbleLogicalSize is the circle's size at 96 DPI: half of the original
// 120 px sprite, matching the phone's compact collapsed pill. It lives in this
// pure file so the placement model builds without the Windows bindings.
const bubbleLogicalSize = 60

type deskMonitor struct {
	Name    string
	Primary bool
	Work    rect
	DPI     uint32
}

// monitorAnchor is the persisted, resolution-independent placement. Side and
// ratioY survive a monitor being unplugged, replugged with another DPI or
// moved to a different part of the virtual desktop.
type monitorAnchor struct {
	Name   string  `json:"name,omitempty"`
	Side   string  `json:"side,omitempty"`
	RatioY float64 `json:"ratioY,omitempty"`
	DPI    uint32  `json:"dpi,omitempty"`
}

// scaleForDPI mirrors win32.go's scaleFor without importing a Win32 binding,
// so this file (and its tests) also build on non-Windows CI.
func scaleForDPI(dpi uint32, logical int32) int32 {
	if dpi == 0 {
		dpi = 96
	}
	return int32(float64(logical)*float64(dpi)/96.0 + 0.5)
}

func primaryMonitor(monitors []deskMonitor) deskMonitor {
	for _, m := range monitors {
		if m.Primary {
			return m
		}
	}
	if len(monitors) > 0 {
		return monitors[0]
	}
	return deskMonitor{Name: "primary", Primary: true, DPI: 96}
}

func overlapArea(a, b rect) int64 {
	left := max64(int64(a.X), int64(b.X))
	top := max64(int64(a.Y), int64(b.Y))
	right := min64(int64(a.X)+int64(a.W), int64(b.X)+int64(b.W))
	bottom := min64(int64(a.Y)+int64(a.H), int64(b.Y)+int64(b.H))
	if right <= left || bottom <= top {
		return 0
	}
	return (right - left) * (bottom - top)
}

func max64(a, b int64) int64 {
	if a > b {
		return a
	}
	return b
}

func min64(a, b int64) int64 {
	if a < b {
		return a
	}
	return b
}

// bestMonitorForRect is the desk-computer "largest overlap wins" rule applied
// to a saved pixel rectangle. A rect entirely outside every work area has no
// match, so the caller falls back to the primary monitor.
func bestMonitorForRect(r rect, monitors []deskMonitor) (deskMonitor, bool) {
	var best deskMonitor
	var bestArea int64
	found := false
	for _, m := range monitors {
		area := overlapArea(r, m.Work)
		if area <= 0 {
			continue
		}
		if !found || area > bestArea {
			best, bestArea, found = m, area, true
		}
	}
	return best, found
}

// anchorFromRect converts a saved v2 pixel position into a v3 monitor anchor.
func anchorFromRect(bubble rect, monitors []deskMonitor) monitorAnchor {
	m, ok := bestMonitorForRect(bubble, monitors)
	if !ok {
		m = primaryMonitor(monitors)
	}
	centerX := int64(bubble.X) + int64(bubble.W)/2
	centerY := int64(bubble.Y) + int64(bubble.H)/2
	side := "right"
	if centerX <= int64(m.Work.X)+int64(m.Work.W)/2 {
		side = "left"
	}
	ratioY := 0.5
	if m.Work.H > 0 {
		ratioY = clamp01(float64(centerY-int64(m.Work.Y)) / float64(m.Work.H))
	}
	return monitorAnchor{Name: m.Name, Side: side, RatioY: ratioY, DPI: m.DPI}
}

// bubbleRectForAnchor rebuilds the bubble with the target monitor's size and
// DPI. The anchor's Y ratio is relative to that monitor's work area, never to
// the virtual desktop origin.
func bubbleRectForAnchor(a monitorAnchor, m deskMonitor, size int32) rect {
	if size <= 0 {
		size = scaleForDPI(m.DPI, bubbleLogicalSize)
	}
	work := m.Work
	if !work.valid() {
		return rect{W: size, H: size}
	}
	var x int32
	if a.Side == "left" {
		x = work.X
	} else {
		x = work.X + work.W - size
	}
	y := work.Y + int32(clamp01(a.RatioY)*float64(work.H)) - size/2
	if y < work.Y {
		y = work.Y
	}
	if maxY := work.Y + work.H - size; y > maxY {
		y = maxY
	}
	return rect{X: x, Y: y, W: size, H: size}
}

// resolveMonitorForState applies the deterministic startup fallback:
// exact S zDevice match, then largest overlap of the saved bubble rect, then
// the primary monitor. Enumeration index is never used as identity.
func resolveMonitorForState(s deskState, monitors []deskMonitor) deskMonitor {
	if s.Monitor.Name != "" {
		for _, m := range monitors {
			if equalFold(m.Name, s.Monitor.Name) {
				return m
			}
		}
	}
	if s.Bubble.valid() {
		if m, ok := bestMonitorForRect(s.Bubble, monitors); ok {
			return m
		}
	}
	return primaryMonitor(monitors)
}

func equalFold(a, b string) bool {
	if len(a) != len(b) {
		return false
	}
	for i := 0; i < len(a); i++ {
		x, y := a[i], b[i]
		if x >= 'A' && x <= 'Z' {
			x += 'a' - 'A'
		}
		if y >= 'A' && y <= 'Z' {
			y += 'a' - 'A'
		}
		if x != y {
			return false
		}
	}
	return true
}
