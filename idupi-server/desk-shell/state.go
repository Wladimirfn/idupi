package main

import (
	"encoding/json"
	"errors"
	"os"
	"path/filepath"
)

// rect is a screen rectangle in physical pixels. The persisted state stores
// physical pixels on purpose: it is what SetWindowPos/GetWindowRect use, so a
// reload restores the exact spot.
type rect struct {
	X int32 `json:"x"`
	Y int32 `json:"y"`
	W int32 `json:"w"`
	H int32 `json:"h"`
}

func (r rect) valid() bool { return r.W > 0 && r.H > 0 }

// deskState is the persisted window state. Every field has a default so a
// legacy or partial JSON file still loads (see loadState).
type deskState struct {
	Version int  `json:"version"`
	Bubble  rect `json:"bubble"`
	Panel   rect `json:"panel"`
}

// currentStateVersion 2 drops the panel geometry a v1 file may carry: the
// removed drawer dock widened the window by 260 px per open, and the restore
// path persisted the inflated width, so those files must start from the
// compact default instead of restoring a panel wider than the design.
const currentStateVersion = 2

// defaultState places the bubble near the bottom-right of the work area and the
// panel centered on it. Sizes are the logical defaults; the caller scales them
// to the current DPI before use.
func defaultState(work rect, bubbleSize, panelW, panelH int32) deskState {
	margin := bubbleSize / 6
	x := work.X + work.W - bubbleSize - margin
	y := work.Y + work.H - bubbleSize - margin
	return deskState{
		Version: currentStateVersion,
		Bubble:  rect{X: x, Y: y, W: bubbleSize, H: bubbleSize},
		Panel: rect{
			X: work.X + (work.W-panelW)/2,
			Y: work.Y + (work.H-panelH)/2,
			W: panelW,
			H: panelH,
		},
	}
}

// normalizeState fills in the defaults for anything a legacy file did not
// carry and migrates an older version. A v1 file keeps the bubble (it is the
// owner's resting place) but drops the persisted panel geometry: its size came
// from the removed drawer dock, and its position is always re-anchored beside
// the bubble on the first show, exactly like a fresh install.
func normalizeState(s deskState, work rect, bubbleSize, panelW, panelH int32) deskState {
	def := defaultState(work, bubbleSize, panelW, panelH)
	legacy := s.Version < currentStateVersion
	if legacy {
		s.Panel = def.Panel
	}
	if !s.Bubble.valid() {
		s.Bubble = def.Bubble
	}
	// The circle is square by definition: a legacy file may carry the old
	// 120 px sprite (or another DPI's size), and the persisted W/H must never
	// win over the current logical size.
	s.Bubble.W, s.Bubble.H = bubbleSize, bubbleSize
	if !s.Panel.valid() {
		s.Panel = def.Panel
	}
	s.Version = currentStateVersion
	return s
}

// clampPanelSize bounds a normal (non-maximized) panel. The width cap keeps a
// file or a resize accident from restoring a panel the drawer dock could only
// have produced; the height never exceeds the work area. A degenerate work
// area leaves the height alone, matching clampRect.
func clampPanelSize(r rect, work rect, maxW int32) rect {
	if !r.valid() {
		return r
	}
	if maxW > 0 && r.W > maxW {
		r.W = maxW
	}
	if work.H > 0 && r.H > work.H {
		r.H = work.H
	}
	return r
}

// loadNormalizedState reads and normalizes a state file in one step. migrated
// reports that an older file was upgraded, so the caller can persist the new
// version instead of migrating again on every start. A missing or corrupt file
// still yields a complete default state; its load error is returned for the
// caller's log.
func loadNormalizedState(path string, work rect, bubbleSize, panelW, panelH, maxPanelW int32) (s deskState, migrated bool, err error) {
	loaded, err := loadState(path)
	if err != nil {
		loaded = deskState{}
	}
	s = normalizeState(loaded, work, bubbleSize, panelW, panelH)
	s.Panel = clampPanelSize(s.Panel, work, maxPanelW)
	return s, err == nil && loaded.Version < currentStateVersion, err
}

// loadState reads the JSON file. A missing or corrupt file reports an error and
// leaves the caller free to use defaults; this function never mutates the file.
func loadState(path string) (deskState, error) {
	data, err := os.ReadFile(path)
	if err != nil {
		return deskState{}, err
	}
	var s deskState
	if err := json.Unmarshal(data, &s); err != nil {
		return deskState{}, err
	}
	return s, nil
}

// saveState writes the JSON file atomically (temp file + rename) so a crash
// mid-write cannot leave a truncated state that the next start cannot read.
func saveState(path string, s deskState) error {
	if path == "" {
		return errors.New("ruta de estado vacía")
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return err
	}
	s.Version = currentStateVersion
	data, err := json.MarshalIndent(s, "", "  ")
	if err != nil {
		return err
	}
	tmp := path + ".tmp"
	if err := os.WriteFile(tmp, data, 0o644); err != nil {
		return err
	}
	return os.Rename(tmp, path)
}

// clampRect keeps a window fully inside the work area. It is pure so a monitor
// unplug or a resolution change can be tested without touching Win32.
func clampRect(r rect, work rect) rect {
	if work.W <= 0 || work.H <= 0 {
		return r
	}
	if r.W > work.W {
		r.W = work.W
	}
	if r.H > work.H {
		r.H = work.H
	}
	if r.X < work.X {
		r.X = work.X
	}
	if r.Y < work.Y {
		r.Y = work.Y
	}
	if r.X+r.W > work.X+work.W {
		r.X = work.X + work.W - r.W
	}
	if r.Y+r.H > work.Y+work.H {
		r.Y = work.Y + work.H - r.H
	}
	return r
}
