package main

import "testing"

func twoMonitors() []deskMonitor {
	return []deskMonitor{
		{Name: `\\.\DISPLAY1`, Primary: true, Work: rect{X: 0, Y: 0, W: 1920, H: 1040}, DPI: 96},
		{Name: `\\.\DISPLAY2`, Work: rect{X: -1920, Y: 0, W: 1920, H: 1040}, DPI: 144},
	}
}

func TestAnchorFromRectUsesDeviceNameAndNegativeCoordinates(t *testing.T) {
	bubble := rect{X: -1880, Y: 936, W: 60, H: 60}
	anchor := anchorFromRect(bubble, twoMonitors())
	if anchor.Name != `\\.\DISPLAY2` {
		t.Fatalf("monitor = %q, want secondary by device name", anchor.Name)
	}
	if anchor.Side != "left" {
		t.Fatalf("side = %q, want left", anchor.Side)
	}
	if anchor.RatioY <= 0.85 || anchor.RatioY > 1 {
		t.Fatalf("ratioY = %v, want near the bottom of the work area", anchor.RatioY)
	}
}

func TestBubbleRectForAnchorUsesTargetDPI(t *testing.T) {
	monitors := twoMonitors()
	secondary := monitors[1]
	size := scaleForDPI(secondary.DPI, bubbleLogicalSize)
	if size != 90 {
		t.Fatalf("scaled size = %d, want 90", size)
	}
	anchor := monitorAnchor{Name: secondary.Name, Side: "right", RatioY: 0.5}
	got := bubbleRectForAnchor(anchor, secondary, size)
	if got.W != size || got.H != size {
		t.Fatalf("size = %+v, want %d", got, size)
	}
	if got.X != secondary.Work.X+secondary.Work.W-size {
		t.Fatalf("x = %d, want right edge %d", got.X, secondary.Work.X+secondary.Work.W-size)
	}
	wantY := secondary.Work.Y + secondary.Work.H/2 - size/2
	if got.Y != wantY {
		t.Fatalf("y = %d, want %d", got.Y, wantY)
	}
}

func TestResolveMonitorForStateFallbacks(t *testing.T) {
	monitors := twoMonitors()
	cases := []struct {
		name string
		s    deskState
		want string
	}{
		{
			name: "exact device name wins over overlap",
			s: deskState{
				Monitor: monitorAnchor{Name: `\\.\DISPLAY2`},
				Bubble:  rect{X: 100, Y: 100, W: 60, H: 60},
			},
			want: `\\.\DISPLAY2`,
		},
		{
			name: "disconnected monitor falls back to largest overlap",
			s: deskState{
				Monitor: monitorAnchor{Name: `\\.\DISPLAY9`},
				Bubble:  rect{X: -1800, Y: 900, W: 60, H: 60},
			},
			want: `\\.\DISPLAY2`,
		},
		{
			name: "no geometry falls back to primary",
			s:    deskState{Monitor: monitorAnchor{Name: `\\.\DISPLAY9`}},
			want: `\\.\DISPLAY1`,
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := resolveMonitorForState(tc.s, monitors)
			if got.Name != tc.want {
				t.Fatalf("monitor = %q, want %q", got.Name, tc.want)
			}
		})
	}
	if len(monitors) > 0 {
		got := resolveMonitorForState(deskState{}, nil)
		if !got.Primary {
			t.Fatal("with no monitors the synthetic primary must still be primary")
		}
	}
}

func TestNormalizeMigratesV2StateToV3(t *testing.T) {
	monitors := twoMonitors()
	legacy := deskState{
		Version: 2,
		Bubble:  rect{X: -1880, Y: 936, W: 60, H: 60},
		Panel:   rect{X: -1500, Y: 200, W: 500, H: 800},
	}
	got := normalizeStateWithMonitor(legacy, monitors, bubbleLogicalSize, panelLogicalW, panelLogicalH)
	if got.Version != currentStateVersion || currentStateVersion != 3 {
		t.Fatalf("version = %d, want 3", got.Version)
	}
	if got.Monitor.Name != `\\.\DISPLAY2` {
		t.Fatalf("migrated monitor = %q", got.Monitor.Name)
	}
	if got.Bubble.W != 90 || got.Bubble.H != 90 {
		t.Fatalf("migrated bubble size = %+v, want scaled 90", got.Bubble)
	}
	if !got.Panel.valid() {
		t.Fatal("migration dropped the panel")
	}
	if got.Panel.X < -1920 || got.Panel.X+got.Panel.W > 0 {
		t.Fatalf("panel outside target monitor: %+v", got.Panel)
	}
}

func TestOverlapAreaHandlesNegativeOrigins(t *testing.T) {
	a := rect{X: -1880, Y: 900, W: 60, H: 60}
	b := rect{X: -1920, Y: 0, W: 1920, H: 1040}
	if got := overlapArea(a, b); got != 3600 {
		t.Fatalf("overlap = %d, want 3600", got)
	}
	if got := overlapArea(rect{X: 100, Y: 100, W: 60, H: 60}, b); got != 0 {
		t.Fatalf("unrelated overlap = %d, want 0", got)
	}
}
