package main

import "testing"

// A toggle during a cell-division transition must not reverse the animation:
// the open that the first click started cannot be closed by a second message
// that arrives while the overlay still owns the window.
func TestPanelToggleIgnoresClicksDuringTheTransition(t *testing.T) {
	if got := decidePanelToggle(true, true, false); got != panelToggleIgnored {
		t.Fatalf("mid-open toggle = %v, want ignored", got)
	}
	if got := decidePanelToggle(true, true, true); got != panelToggleIgnored {
		t.Fatalf("mid-close toggle = %v, want ignored", got)
	}
	if got := decidePanelToggle(false, false, false); got != panelToggleWait {
		t.Fatalf("toggle before the WebView is ready = %v, want wait", got)
	}
	if got := decidePanelToggle(true, false, false); got != panelToggleShow {
		t.Fatalf("hidden panel = %v, want show", got)
	}
	if got := decidePanelToggle(true, false, true); got != panelToggleHide {
		t.Fatalf("visible panel = %v, want hide", got)
	}
}

func TestPanelToggleLabelsAreStableLogTokens(t *testing.T) {
	cases := []struct {
		decision panelToggle
		want     string
	}{
		{panelToggleIgnored, "animacion"},
		{panelToggleWait, "espera"},
		{panelToggleShow, "mostrar"},
		{panelToggleHide, "ocultar"},
	}
	for _, tc := range cases {
		if got := tc.decision.label(); got != tc.want {
			t.Errorf("%v label = %q, want %q", tc.decision, got, tc.want)
		}
	}
}

func TestToggleDebounceSwallowsImmediateSecondToggle(t *testing.T) {
	if toggleDebounced(0, 1000) {
		t.Fatal("the first toggle must never debounce")
	}
	if !toggleDebounced(1000, 1000) {
		t.Fatal("a toggle in the same millisecond must debounce")
	}
	if !toggleDebounced(1000, 1000+toggleDebounceMillis-1) {
		t.Fatal("a toggle inside the window must debounce")
	}
	if toggleDebounced(1000, 1000+toggleDebounceMillis) {
		t.Fatal("a toggle after the window must pass")
	}
	if toggleDebounced(1000, 999) {
		t.Fatal("a clock going backwards must not debounce forever")
	}
}

// A tray double-click is LEFTUP, DBLCLK, LEFTUP. Toggling on both ups opens
// and immediately closes the panel, which is the reported flicker.
func TestTrayDoubleClickTogglesOnce(t *testing.T) {
	var clicks trayClickTracker
	if !clicks.leftUp() {
		t.Fatal("a single left-up must toggle")
	}
	clicks.doubleClick()
	if clicks.leftUp() {
		t.Fatal("the second up of a double-click must not toggle again")
	}
	if !clicks.leftUp() {
		t.Fatal("a later single click must toggle again")
	}
}
