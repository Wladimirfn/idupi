//go:build windows

package main

import "testing"

// A closing or pinched-open transition keeps the panel counted as open for the
// liquid target, so the bubble does not refill while the window is hidden
// behind the blob.
func TestPanelStaysOpenWhileTheCellIsSealed(t *testing.T) {
	a := &app{}
	if a.panelOpenNow() {
		t.Fatal("a fresh app reports the panel open")
	}
	cell := &cellDivision{}
	cell.sealed.Store(true)
	a.cell = cell
	if !a.panelOpenNow() {
		t.Fatal("a sealed cell must keep the liquid drained")
	}
	cell.sealed.Store(false)
	if a.panelOpenNow() {
		t.Fatal("an unsealed cell must release the liquid target")
	}
}

// An absurd bounding box (a corrupt persisted panel) must never allocate the
// transition buffers; the caller falls back to the instant show/hide.
func TestCellDivisionRejectsAbsurdBounds(t *testing.T) {
	cell := &cellDivision{}
	cell.hwnd.Store(1)
	spec := cellSpec{Direction: cellSplit}
	if cell.start(spec, rect{X: 0, Y: 0, W: 4000, H: 4000}, rgba{}, cellHooks{}) {
		t.Fatal("a 16M-pixel box was accepted")
	}
	if cell.busy.Load() {
		t.Fatal("a refused transition left the busy latch set")
	}
	if cell.start(spec, rect{X: 0, Y: 0, W: 0, H: 10}, rgba{}, cellHooks{}) {
		t.Fatal("a degenerate box was accepted")
	}
}
