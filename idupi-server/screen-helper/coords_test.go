package main

import "testing"

func TestVirtualBoundsUnionsAllMonitors(t *testing.T) {
	// Left monitor starts at x=-1920 on the target machine.
	all := []Bounds{
		{X: -1920, Y: 0, W: 1920, H: 1080},
		{X: 0, Y: 0, W: 1920, H: 1080},
	}
	got := VirtualBounds(all)
	want := Bounds{X: -1920, Y: 0, W: 3840, H: 1080}
	if got != want {
		t.Fatalf("got %+v, want %+v", got, want)
	}
}

func TestAbsolutePointerSingleMonitorAtOrigin(t *testing.T) {
	m := Bounds{X: 0, Y: 0, W: 1920, H: 1080}
	v := m

	x, y := AbsolutePointer(m, v, 0, 0)
	if x != 0 || y != 0 {
		t.Fatalf("origin: got (%d,%d), want (0,0)", x, y)
	}
	x, y = AbsolutePointer(m, v, 1, 1)
	if x != 65535 || y != 65535 {
		t.Fatalf("far corner: got (%d,%d), want (65535,65535)", x, y)
	}
}

func TestAbsolutePointerNegativeOriginMonitor(t *testing.T) {
	left := Bounds{X: -1920, Y: 0, W: 1920, H: 1080}
	right := Bounds{X: 0, Y: 0, W: 1920, H: 1080}
	v := Bounds{X: -1920, Y: 0, W: 3840, H: 1080}

	// nx=0 on the left monitor is the virtual desktop's left edge.
	x, _ := AbsolutePointer(left, v, 0, 0.5)
	if x != 0 {
		t.Fatalf("left edge of left monitor: got %d, want 0", x)
	}
	// nx=1 on the left monitor is the seam between monitors, not the
	// desktop's right edge. It lands on the monitor's last pixel (x=-1),
	// which maps slightly below the exact midpoint: 1919 * 65535 / 3839.
	x, _ = AbsolutePointer(left, v, 1, 0.5)
	if x != 32759 {
		t.Fatalf("seam: got %d, want 32759 (pixel-grid midpoint)", x)
	}
	// nx=1 on the right monitor is the virtual desktop's right edge.
	x, _ = AbsolutePointer(right, v, 1, 0.5)
	if x != 65535 {
		t.Fatalf("right edge: got %d, want 65535", x)
	}
}

func TestAbsolutePointerClampsOutOfRange(t *testing.T) {
	m := Bounds{X: 0, Y: 0, W: 1920, H: 1080}

	x, y := AbsolutePointer(m, m, -0.2, 1.5)
	if x != 0 || y != 65535 {
		t.Fatalf("clamped: got (%d,%d), want (0,65535)", x, y)
	}
}

func TestAbsolutePointerRejectsDegenerateBounds(t *testing.T) {
	m := Bounds{X: 0, Y: 0, W: 0, H: 10}
	if _, _, ok := pointerChecked(m, m, 0.5, 0.5); ok {
		t.Fatal("expected failure for zero-width monitor")
	}
}

func TestSelectBoundsPicksOneMonitorIncludingNegativeOrigin(t *testing.T) {
	all := []Bounds{
		{X: -1920, Y: 0, W: 1920, H: 1080},
		{X: 0, Y: 0, W: 2560, H: 1440},
	}
	got, idx, ok := SelectBounds(all, 0)
	if !ok || idx != 0 || got.X != -1920 || got.W != 1920 {
		t.Fatalf("left monitor: got %+v idx=%d ok=%v", got, idx, ok)
	}
	got, idx, ok = SelectBounds(all, 1)
	if !ok || idx != 1 || got.X != 0 || got.W != 2560 {
		t.Fatalf("right monitor: got %+v idx=%d ok=%v", got, idx, ok)
	}
}

func TestSelectBoundsClampsAndRefusesDegenerateLists(t *testing.T) {
	all := []Bounds{{X: 0, Y: 0, W: 1920, H: 1080}}
	if _, idx, ok := SelectBounds(all, 7); !ok || idx != 0 {
		t.Fatalf("clamp high: idx=%d ok=%v", idx, ok)
	}
	if _, idx, ok := SelectBounds(all, -3); !ok || idx != 0 {
		t.Fatalf("clamp low: idx=%d ok=%v", idx, ok)
	}
	if _, _, ok := SelectBounds(nil, 0); ok {
		t.Fatal("expected failure for an empty monitor list")
	}
	if _, _, ok := SelectBounds([]Bounds{{X: 0, Y: 0, W: 0, H: 1080}}, 0); ok {
		t.Fatal("expected failure for a degenerate monitor")
	}
}

func TestShotSizeCapsTheLongSide(t *testing.T) {
	cases := []struct {
		w, h, max, wantW, wantH int32
	}{
		{2560, 1440, 1280, 1280, 720},
		{1440, 2560, 1280, 720, 1280},
		{800, 600, 1280, 800, 600},
		{1920, 1080, 1000, 1000, 563},
		{0, 100, 1280, 0, 0},
		{100, 100, 0, 0, 0},
	}
	for _, tc := range cases {
		gotW, gotH := ShotSize(tc.w, tc.h, tc.max)
		if gotW != tc.wantW || gotH != tc.wantH {
			t.Errorf("ShotSize(%d,%d,%d) = (%d,%d), want (%d,%d)",
				tc.w, tc.h, tc.max, gotW, gotH, tc.wantW, tc.wantH)
		}
	}
}

func TestProcessBaseNameNormalisesPaths(t *testing.T) {
	cases := map[string]string{
		`C:\Program Files\Bitwarden\Bitwarden.exe`: "bitwarden",
		`C:/Windows/System32/consent.exe`:          "consent",
		`C:\Apps\1Password\1Password.exe`:          "1password",
		"chrome.exe":                               "chrome",
		"":                                         "",
	}
	for input, want := range cases {
		if got := ProcessBaseName(input); got != want {
			t.Errorf("ProcessBaseName(%q) = %q, want %q", input, got, want)
		}
	}
}

func TestRegionBoundsIntersectsAndRefuses(t *testing.T) {
	source := Bounds{X: -1920, Y: 0, W: 3840, H: 1080}
	got, reason := RegionBounds(source, nil)
	if reason != "" || got != source {
		t.Fatalf("nil region = %+v %q", got, reason)
	}
	region := Bounds{X: -900, Y: 100, W: 400, H: 300}
	got, reason = RegionBounds(source, &region)
	if reason != "" || got != region {
		t.Fatalf("inside region = %+v %q", got, reason)
	}
	edge := Bounds{X: -100, Y: 1000, W: 400, H: 300}
	got, reason = RegionBounds(source, &edge)
	if reason != "" || got != (Bounds{X: -100, Y: 1000, W: 400, H: 80}) {
		t.Fatalf("clipped region = %+v %q", got, reason)
	}
	outside := Bounds{X: 5000, Y: 5000, W: 10, H: 10}
	if _, reason = RegionBounds(source, &outside); reason == "" {
		t.Fatal("outside region must be refused")
	}
	empty := Bounds{X: 0, Y: 0, W: 0, H: 10}
	if _, reason = RegionBounds(source, &empty); reason == "" {
		t.Fatal("empty region must be refused")
	}
}
