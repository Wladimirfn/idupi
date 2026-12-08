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

func TestPanelDefaultsMatchTheCompactReference(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	s := defaultState(work, bubbleLogicalSize, panelLogicalW, panelLogicalH)
	if s.Panel.W != 420 || s.Panel.H != 640 {
		t.Fatalf("default panel = %dx%d, want 420x640", s.Panel.W, s.Panel.H)
	}
	if panelMaxLogicalW != 840 {
		t.Fatalf("max normal width = %d, want 2x the default", panelMaxLogicalW)
	}
}

// A v1 file can carry the width the removed drawer dock persisted (1157 px).
// The migration keeps the owner's bubble and drops that panel geometry.
func TestNormalizeMigratesAnOlderPanelToTheCompactDefault(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	bubble := rect{X: 1848, Y: 968, W: 60, H: 60}
	legacy := deskState{
		Version: 1,
		Bubble:  bubble,
		Panel:   rect{X: 695, Y: 287, W: 1157, H: 720},
	}
	s := normalizeState(legacy, work, bubbleLogicalSize, panelLogicalW, panelLogicalH)
	if s.Bubble.X != bubble.X || s.Bubble.Y != bubble.Y {
		t.Fatalf("migration moved the bubble: %+v", s.Bubble)
	}
	if s.Panel.W != panelLogicalW || s.Panel.H != panelLogicalH {
		t.Fatalf("migrated panel = %dx%d, want %dx%d", s.Panel.W, s.Panel.H, panelLogicalW, panelLogicalH)
	}
	if s.Version != currentStateVersion {
		t.Fatalf("version = %d, want %d", s.Version, currentStateVersion)
	}
}

func TestNormalizeKeepsACurrentVersionPanel(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	panel := rect{X: 300, Y: 40, W: 500, H: 800}
	s := normalizeState(deskState{
		Version: currentStateVersion,
		Bubble:  rect{X: 10, Y: 20, W: 60, H: 60},
		Panel:   panel,
	}, work, bubbleLogicalSize, panelLogicalW, panelLogicalH)
	if s.Panel != panel {
		t.Fatalf("current panel changed: %+v, want %+v", s.Panel, panel)
	}
}

func TestClampPanelSize(t *testing.T) {
	work := rect{X: 0, Y: 0, W: 1920, H: 900}
	cases := []struct {
		name string
		in   rect
		want rect
	}{
		{"inside", rect{X: 10, Y: 10, W: 500, H: 700}, rect{X: 10, Y: 10, W: 500, H: 700}},
		{"too wide", rect{X: 10, Y: 10, W: 1157, H: 720}, rect{X: 10, Y: 10, W: 840, H: 720}},
		{"too tall", rect{X: 10, Y: 10, W: 500, H: 1200}, rect{X: 10, Y: 10, W: 500, H: 900}},
		{"both", rect{X: 10, Y: 10, W: 2000, H: 1200}, rect{X: 10, Y: 10, W: 840, H: 900}},
	}
	for _, tc := range cases {
		if got := clampPanelSize(tc.in, work, panelMaxLogicalW); got != tc.want {
			t.Errorf("%s: clampPanelSize = %+v, want %+v", tc.name, got, tc.want)
		}
	}
	// A degenerate work area leaves the height alone, like clampRect.
	if got := clampPanelSize(rect{X: 0, Y: 0, W: 500, H: 1200}, rect{}, panelMaxLogicalW); got.H != 1200 {
		t.Errorf("empty work area changed the height: %+v", got)
	}
}

// The shell loads an older file, normalizes it and writes the upgraded state
// back, all through loadNormalizedState + saveState.
func TestLoadNormalizedStateMigratesAndCanPersist(t *testing.T) {
	dir := t.TempDir()
	path := filepath.Join(dir, "desk-shell.json")
	legacy, _ := json.Marshal(map[string]any{
		"version": 1,
		"bubble":  map[string]int{"x": 1848, "y": 968, "w": 60, "h": 60},
		"panel":   map[string]int{"x": 695, "y": 287, "w": 1157, "h": 720},
	})
	if err := os.WriteFile(path, legacy, 0o644); err != nil {
		t.Fatal(err)
	}
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	s, migrated, err := loadNormalizedState(path, work, bubbleLogicalSize, panelLogicalW, panelLogicalH, panelMaxLogicalW)
	if err != nil {
		t.Fatalf("loadNormalizedState: %v", err)
	}
	if !migrated {
		t.Fatal("a v1 file was not reported as migrated")
	}
	if s.Bubble.X != 1848 || s.Bubble.Y != 968 {
		t.Fatalf("migration dropped the bubble: %+v", s.Bubble)
	}
	if s.Panel.W != 420 || s.Panel.H != 640 {
		t.Fatalf("panel = %+v, want the compact default", s.Panel)
	}
	if err := saveState(path, s); err != nil {
		t.Fatalf("saveState: %v", err)
	}
	again, err := loadState(path)
	if err != nil {
		t.Fatalf("loadState: %v", err)
	}
	if again.Version != currentStateVersion || again.Panel.W != 420 || again.Panel.H != 640 {
		t.Fatalf("persisted migration = %+v", again)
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
