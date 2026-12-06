package main

import "testing"

func TestMaximizeRestoreAndReanchor(t *testing.T) {
	work := rect{X: -1920, Y: 0, W: 1920, H: 1040}
	original := rect{X: -1400, Y: 100, W: 460, H: 720}
	var geometry panelDockGeometry
	maximized := geometry.toggleMaximize(original, work)
	if maximized != work || !geometry.maximized {
		t.Fatalf("maximize = %+v, state %+v; want work area", maximized, geometry)
	}
	candidate := rect{X: -1000, Y: 20, W: 460, H: 700}
	otherWork := rect{X: -1600, Y: 0, W: 1600, H: 900}
	if got := geometry.anchorRect(candidate, otherWork); got != otherWork {
		t.Fatalf("maximized reanchor = %+v, want %+v", got, otherWork)
	}
	restored := geometry.toggleMaximize(maximized, work)
	if restored != original || geometry.maximized {
		t.Fatalf("restore = %+v, state %+v; want %+v", restored, geometry, original)
	}
}

func TestMaximizeIgnoresAnInvalidWorkArea(t *testing.T) {
	var geometry panelDockGeometry
	current := rect{X: 40, Y: 60, W: 460, H: 720}
	if got := geometry.toggleMaximize(current, rect{}); got != current || geometry.maximized {
		t.Fatalf("toggleMaximize with an empty work area = %+v, state %+v; want %+v unchanged", got, geometry, current)
	}
}

func TestRestoreClampsToAShrunkWorkArea(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	original := rect{X: 1000, Y: 100, W: 460, H: 720}
	var geometry panelDockGeometry
	maximized := geometry.toggleMaximize(original, work)
	shrunk := rect{X: 0, Y: 0, W: 900, H: 700}
	restored := geometry.toggleMaximize(maximized, shrunk)
	want := clampRect(original, shrunk)
	if restored != want {
		t.Fatalf("restore after shrink = %+v, want %+v", restored, want)
	}
}

func TestAnchorRectPassesThroughWhenNormal(t *testing.T) {
	var geometry panelDockGeometry
	candidate := rect{X: 100, Y: 100, W: 460, H: 720}
	if got := geometry.anchorRect(candidate, rect{X: 0, Y: 0, W: 1920, H: 1040}); got != candidate {
		t.Fatalf("anchorRect = %+v, want the candidate %+v", got, candidate)
	}
}
