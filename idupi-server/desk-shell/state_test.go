package main

import (
	"encoding/json"
	"os"
	"path/filepath"
	"testing"
)

func TestDefaultStatePlacesBubbleBottomRight(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	s := defaultState(work, 120, 460, 720)
	if s.Bubble.X+s.Bubble.W > work.W || s.Bubble.Y+s.Bubble.H > work.H {
		t.Errorf("bubble outside work area: %+v", s.Bubble)
	}
	if s.Bubble.X < work.W/2 || s.Bubble.Y < work.H/2 {
		t.Errorf("bubble not near bottom-right: %+v", s.Bubble)
	}
	if s.Panel.W != 460 || s.Panel.H != 720 {
		t.Errorf("panel size = %+v", s.Panel)
	}
	if s.Version != currentStateVersion {
		t.Errorf("version = %d", s.Version)
	}
}

func TestNormalizeLegacyStateFillsDefaults(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1600, H: 900}
	// A file with only the bubble: the panel and version must be filled.
	s := normalizeState(deskState{Bubble: rect{X: 10, Y: 20, W: 100, H: 100}}, work, 120, 460, 720)
	if s.Bubble.X != 10 || s.Bubble.Y != 20 {
		t.Errorf("kept bubble = %+v", s.Bubble)
	}
	if !s.Panel.valid() {
		t.Errorf("panel did not get a default: %+v", s.Panel)
	}
	if s.Version != currentStateVersion {
		t.Errorf("version = %d", s.Version)
	}

	// An empty object must not panic and must produce a complete state.
	var empty deskState
	s = normalizeState(empty, work, 120, 460, 720)
	if !s.Bubble.valid() || !s.Panel.valid() {
		t.Errorf("empty state not normalised: %+v", s)
	}
}

func TestLoadStateMissingAndCorrupt(t *testing.T) {
	dir := t.TempDir()
	if _, err := loadState(filepath.Join(dir, "missing.json")); err == nil {
		t.Fatal("expected an error for a missing file")
	}
	corrupt := filepath.Join(dir, "corrupt.json")
	if err := os.WriteFile(corrupt, []byte("{not json"), 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := loadState(corrupt); err == nil {
		t.Fatal("expected an error for corrupt JSON")
	}
}

func TestStateRoundTripAndLegacyFields(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "state.json")
	want := deskState{
		Bubble: rect{X: 100, Y: 200, W: 120, H: 120},
		Panel:  rect{X: 300, Y: 40, W: 500, H: 800},
	}
	if err := saveState(path, want); err != nil {
		t.Fatalf("saveState: %v", err)
	}
	if entries, err := os.ReadDir(dir); err == nil {
		for _, e := range entries {
			if filepath.Ext(e.Name()) == ".tmp" {
				t.Errorf("temporary file left behind: %s", e.Name())
			}
		}
	}
	got, err := loadState(path)
	if err != nil {
		t.Fatalf("loadState: %v", err)
	}
	if got.Bubble != want.Bubble || got.Panel != want.Panel {
		t.Errorf("round trip = %+v, want %+v", got, want)
	}
	if got.Version != currentStateVersion {
		t.Errorf("version = %d", got.Version)
	}

	// Unknown keys must not break loading (forward compatibility).
	data, _ := json.Marshal(map[string]any{
		"version": 1,
		"bubble":  map[string]int{"x": 1, "y": 2, "w": 3, "h": 4},
		"future":  true,
	})
	unknown := filepath.Join(dir, "unknown.json")
	if err := os.WriteFile(unknown, data, 0o644); err != nil {
		t.Fatal(err)
	}
	if _, err := loadState(unknown); err != nil {
		t.Errorf("unknown fields rejected: %v", err)
	}
}

func TestClampRect(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1080}
	cases := []struct {
		name string
		in   rect
		want rect
	}{
		{"inside", rect{X: 10, Y: 10, W: 100, H: 100}, rect{X: 10, Y: 10, W: 100, H: 100}},
		{"negative", rect{X: -50, Y: -20, W: 100, H: 100}, rect{X: 0, Y: 0, W: 100, H: 100}},
		{"past right", rect{X: 1900, Y: 10, W: 100, H: 100}, rect{X: 1820, Y: 10, W: 100, H: 100}},
		{"past bottom", rect{X: 10, Y: 1050, W: 100, H: 100}, rect{X: 10, Y: 980, W: 100, H: 100}},
		{"too wide", rect{X: 0, Y: 0, W: 3000, H: 100}, rect{X: 0, Y: 0, W: 1920, H: 100}},
	}
	for _, tc := range cases {
		if got := clampRect(tc.in, work); got != tc.want {
			t.Errorf("%s: clampRect = %+v, want %+v", tc.name, got, tc.want)
		}
	}
	// A negative-origin monitor keeps windows at/after its origin.
	left := rect{X: -1920, Y: 0, W: 1920, H: 1080}
	if got := clampRect(rect{X: -3000, Y: 10, W: 100, H: 100}, left); got.X != -1920 {
		t.Errorf("left monitor clamp = %+v", got)
	}
	if got := clampRect(rect{X: 1, Y: 1, W: 10, H: 10}, rect{}); got.X != 1 {
		t.Errorf("empty work area must leave the rect alone: %+v", got)
	}
}
