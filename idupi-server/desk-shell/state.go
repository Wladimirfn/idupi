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
// legacy or partial JSON file still loads (see loadState). Only geometry and
// placement live here: answers, errors and steps are never persisted.
type deskState struct {
	Version int           `json:"version"`
	Bubble  rect          `json:"bubble"`
	Panel   rect          `json:"panel"`
	Monitor monitorAnchor `json:"monitor,omitempty"`
}

// v2 dropped the panel geometry a v1 file may carry. v3 keeps that compact
// panel but replaces the raw primary-work-area clamp with a monitor device
// name and a side/ratioY anchor, so a bubble on a secondary display survives
// a restart or a DPI change.
const currentStateVersion = 3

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
	return normalizeStateWithMonitor(
		s,
		[]deskMonitor{{Name: "primary", Primary: true, Work: work, DPI: 96}},
		bubbleSize, panelW, panelH,
	)
}

// normalizeStateWithMonitor migrates a v1/v2 file to v3 and resolves the
// saved placement against the real monitor topology. A v2 file carries only
// raw pixels, so the bubble position becomes an anchor on the monitor with
// the largest overlap; v3 keeps its device name and only re-scales the bubble
// for the target monitor's effective DPI.
func normalizeStateWithMonitor(s deskState, monitors []deskMonitor, bubbleSize, panelW, panelH int32) deskState {
	// Resolve the saved identity BEFORE replacing any pixels: a v2 file has no
	// device name, so its raw rect is the only evidence of which monitor it
	// was on.
	selected := resolveMonitorForState(s, monitors)
	work := selected.Work
	// Callers pass logical sizes; the target monitor's effective DPI decides
	// the physical pixels, so a secondary at 144 DPI gets a larger bubble.
	bubbleSize = scaleForDPI(selected.DPI, bubbleSize)
	panelW = scaleForDPI(selected.DPI, panelW)
	panelH = scaleForDPI(selected.DPI, panelH)
	def := defaultState(work, bubbleSize, panelW, panelH)
	if s.Version < 2 {
		// The removed drawer dock inflated v1 panel widths; start compact.
		s.Panel = def.Panel
	}
	if !s.Bubble.valid() {
		// A fresh install keeps the bottom-right resting place.
		s.Bubble = def.Bubble
	}
	if s.Monitor.Name == "" {
		s.Monitor = anchorFromRect(s.Bubble, monitors)
	}
	s.Monitor.Name = selected.Name
	s.Monitor.DPI = selected.DPI
	if s.Monitor.Side != "left" && s.Monitor.Side != "right" {
		s.Monitor.Side = "right"
	}
	if s.Monitor.RatioY < 0 || s.Monitor.RatioY > 1 {
		s.Monitor.RatioY = anchorFromRect(s.Bubble, monitors).RatioY
	}
	if s.Version >= currentStateVersion {
		// A v3 file stores the anchor, so the saved pixels may be stale after a
		// DPI or topology change; rebuild them on the target monitor.
		s.Bubble = bubbleRectForAnchor(s.Monitor, selected, bubbleSize)
	} else {
		// A v1/v2 file has no anchor: keep the owner's exact spot on the
		// resolved monitor and only refresh the sprite size for its DPI.
		s.Bubble = clampRect(s.Bubble, work)
		s.Bubble.W, s.Bubble.H = bubbleSize, bubbleSize
	}
	if !s.Panel.valid() {
		s.Panel = def.Panel
	}
	s.Panel = clampRect(s.Panel, work)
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
	return loadNormalizedStateForMonitors(
		path,
		[]deskMonitor{{Name: "primary", Primary: true, Work: work, DPI: 96}},
		bubbleSize, panelW, panelH, maxPanelW,
	)
}

// loadNormalizedStateForMonitors resolves the saved anchor against the
// topology the shell actually sees at startup. A monitor that was unplugged
// falls back to overlap and then to primary, never to a forced primary clamp.
func loadNormalizedStateForMonitors(path string, monitors []deskMonitor, bubbleSize, panelW, panelH, maxPanelW int32) (s deskState, migrated bool, err error) {
	loaded, err := loadState(path)
	if err != nil {
		loaded = deskState{}
	}
	s = normalizeStateWithMonitor(loaded, monitors, bubbleSize, panelW, panelH)
	selected := resolveMonitorForState(s, monitors)
	s.Panel = clampPanelSize(s.Panel, selected.Work, scaleForDPI(selected.DPI, maxPanelW))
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
