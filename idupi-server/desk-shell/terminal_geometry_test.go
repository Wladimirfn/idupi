package main

import "testing"

func TestTerminalTabRectMirrorsTheOuterPanelEdge(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	panel := rect{X: 500, Y: 100, W: 460, H: 720}
	tests := []struct {
		name       string
		onRight    bool
		want       rect
		wantInside bool
	}{
		{name: "panel left of bubble uses left edge", onRight: false, want: rect{X: 478, Y: 308, W: 22, H: 64}},
		{name: "panel right of bubble uses right edge", onRight: true, want: rect{X: 960, Y: 308, W: 22, H: 64}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, inside := terminalTabRect(panel, tt.onRight, work, 96)
			if got != tt.want || inside != tt.wantInside {
				t.Fatalf("terminalTabRect() = %+v, inside %v; want %+v, inside %v", got, inside, tt.want, tt.wantInside)
			}
		})
	}
}

func TestTerminalTabRectScalesAndFallsInsideAtWorkAreaEdge(t *testing.T) {
	tests := []struct {
		name       string
		panel      rect
		work       rect
		onRight    bool
		dpi        uint32
		want       rect
		wantInside bool
	}{
		{
			name: "DPI scaled", panel: rect{X: 500, Y: 100, W: 575, H: 900}, work: rect{X: 0, Y: 0, W: 1920, H: 1040}, dpi: 120,
			want: rect{X: 472, Y: 360, W: 28, H: 80},
		},
		{
			name: "maximized left edge falls inside", panel: rect{X: 0, Y: 0, W: 1920, H: 1040}, work: rect{X: 0, Y: 0, W: 1920, H: 1040}, dpi: 96,
			want: rect{X: 0, Y: 314, W: 22, H: 64}, wantInside: true,
		},
		{
			name: "maximized right edge falls inside", panel: rect{X: 0, Y: 0, W: 1920, H: 1040}, work: rect{X: 0, Y: 0, W: 1920, H: 1040}, onRight: true, dpi: 96,
			want: rect{X: 1898, Y: 314, W: 22, H: 64}, wantInside: true,
		},
		{
			name: "negative origin left edge falls inside", panel: rect{X: -1920, Y: 0, W: 1920, H: 1040}, work: rect{X: -1920, Y: 0, W: 1920, H: 1040}, dpi: 96,
			want: rect{X: -1920, Y: 314, W: 22, H: 64}, wantInside: true,
		},
		{
			name: "short panel stays below header", panel: rect{X: 500, Y: 100, W: 460, H: 520}, work: rect{X: 0, Y: 0, W: 1920, H: 1040}, dpi: 96,
			want: rect{X: 478, Y: 250, W: 22, H: 64},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, inside := terminalTabRect(tt.panel, tt.onRight, tt.work, tt.dpi)
			if got != tt.want || inside != tt.wantInside {
				t.Fatalf("terminalTabRect() = %+v, inside %v; want %+v, inside %v", got, inside, tt.want, tt.wantInside)
			}
		})
	}
}

func TestDrawerGrowShrinkKeepsInnerEdge(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	tests := []struct {
		name    string
		current rect
		onRight bool
		grown   rect
	}{
		{
			name: "leftwards keeps right edge", current: rect{X: 1000, Y: 100, W: 460, H: 720},
			grown: rect{X: 740, Y: 100, W: 720, H: 720},
		},
		{
			name: "rightwards keeps left edge", current: rect{X: 100, Y: 100, W: 460, H: 720}, onRight: true,
			grown: rect{X: 100, Y: 100, W: 720, H: 720},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			var geometry panelDockGeometry
			got := geometry.setDrawer(true, tt.current, tt.onRight, work, 96)
			if got != tt.grown {
				t.Fatalf("open rect = %+v, want %+v", got, tt.grown)
			}
			if !geometry.drawerOpen {
				t.Fatal("drawer did not open")
			}
			got = geometry.setDrawer(false, got, tt.onRight, work, 96)
			if got != tt.current {
				t.Fatalf("closed rect = %+v, want %+v", got, tt.current)
			}
			if geometry.drawerOpen {
				t.Fatal("drawer did not close")
			}
		})
	}
}

func TestDrawerClampsOnBothMonitors(t *testing.T) {
	tests := []struct {
		name     string
		work     rect
		current  rect
		onRight  bool
		wantOpen rect
	}{
		{
			name: "primary left clamp", work: rect{X: 0, Y: 0, W: 1920, H: 1040}, current: rect{X: 100, Y: 100, W: 460, H: 720},
			wantOpen: rect{X: 0, Y: 100, W: 560, H: 720},
		},
		{
			name: "primary right clamp", work: rect{X: 0, Y: 0, W: 1920, H: 1040}, current: rect{X: 1500, Y: 100, W: 400, H: 720}, onRight: true,
			wantOpen: rect{X: 1500, Y: 100, W: 420, H: 720},
		},
		{
			name: "negative origin left clamp", work: rect{X: -1920, Y: 0, W: 1920, H: 1040}, current: rect{X: -1900, Y: 100, W: 460, H: 720},
			wantOpen: rect{X: -1920, Y: 100, W: 480, H: 720},
		},
		{
			name: "negative origin right clamp", work: rect{X: -1920, Y: 0, W: 1920, H: 1040}, current: rect{X: -300, Y: 100, W: 280, H: 720}, onRight: true,
			wantOpen: rect{X: -300, Y: 100, W: 300, H: 720},
		},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			var geometry panelDockGeometry
			got := geometry.setDrawer(true, tt.current, tt.onRight, tt.work, 96)
			if got != tt.wantOpen {
				t.Fatalf("open rect = %+v, want %+v", got, tt.wantOpen)
			}
			if got.X < tt.work.X || got.X+got.W > tt.work.X+tt.work.W {
				t.Fatalf("open rect escapes work area: %+v", got)
			}
			closed := geometry.setDrawer(false, got, tt.onRight, tt.work, 96)
			if closed != tt.current {
				t.Fatalf("closed rect = %+v, want %+v", closed, tt.current)
			}
		})
	}
}

func TestMaximizeRestoreAndReanchor(t *testing.T) {
	work := rect{X: -1920, Y: 0, W: 1920, H: 1040}
	original := rect{X: -1400, Y: 100, W: 460, H: 720}
	var geometry panelDockGeometry
	expanded := geometry.setDrawer(true, original, false, work, 96)
	if expanded.W != original.W+260 {
		t.Fatalf("expanded width = %d", expanded.W)
	}
	maximized := geometry.toggleMaximize(expanded, work)
	if maximized != work || !geometry.maximized {
		t.Fatalf("maximize = %+v, state %+v; want work area", maximized, geometry)
	}
	candidate := rect{X: -1000, Y: 20, W: 720, H: 700}
	if got := geometry.anchorRect(candidate, rect{X: -1600, Y: 0, W: 1600, H: 900}); got != (rect{X: -1600, Y: 0, W: 1600, H: 900}) {
		t.Fatalf("maximized reanchor = %+v", got)
	}
	restored := geometry.toggleMaximize(maximized, work)
	if restored != expanded || geometry.maximized {
		t.Fatalf("restore = %+v, state %+v; want %+v", restored, geometry, expanded)
	}
}

func TestDrawerToggleWhileMaximizedChangesRestoreRect(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	original := rect{X: 1000, Y: 100, W: 460, H: 720}
	var geometry panelDockGeometry
	maximized := geometry.toggleMaximize(original, work)
	if got := geometry.setDrawer(true, maximized, false, work, 96); got != work {
		t.Fatalf("opening while maximized changed the work-area rect: %+v", got)
	}
	restored := geometry.toggleMaximize(maximized, work)
	want := rect{X: 740, Y: 100, W: 720, H: 720}
	if restored != want {
		t.Fatalf("restored expanded rect = %+v, want %+v", restored, want)
	}
	closed := geometry.setDrawer(false, restored, false, work, 96)
	if closed != original {
		t.Fatalf("closed restored rect = %+v, want %+v", closed, original)
	}
}
