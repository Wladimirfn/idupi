package main

// Pure decisions shared by the three ways to toggle the panel (bubble click,
// tray icon, global hotkey). Keeping them here lets the animation-vs-click race
// be exercised without a window: the panel must ignore a toggle while a
// cell-division transition owns the window, wait when the WebView is not ready,
// and only then honour the click against the window's own visibility.

type panelToggle int

const (
	panelToggleIgnored panelToggle = iota // a transition is already moving the panel
	panelToggleWait                       // the panel window exists but is not ready yet
	panelToggleShow                       // hidden: show it
	panelToggleHide                       // visible: hide it
)

// decidePanelToggle reads the live flags in the order the shell owns them.
// animating wins over everything: a second toggle inside the ~380 ms open or
// ~320 ms close would otherwise reverse the transition halfway through.
func decidePanelToggle(ready, animating, visible bool) panelToggle {
	if animating {
		return panelToggleIgnored
	}
	if !ready {
		return panelToggleWait
	}
	if visible {
		return panelToggleHide
	}
	return panelToggleShow
}

// label is the Spanish outcome token written to the log line, never content.
func (d panelToggle) label() string {
	switch d {
	case panelToggleWait:
		return "espera"
	case panelToggleShow:
		return "mostrar"
	case panelToggleHide:
		return "ocultar"
	}
	return "animacion"
}

// toggleDebounceMillis swallows a second toggle that lands within this
// window of the previous one. The cell animation already shields its own
// ~380 ms, but an instant (non-animated) show/hide has no busy period, so a
// bouncing click, a DBLCLK that slips past as a second up, or a hotkey repeat
// would flash the panel open and shut again ("se abre y se cierra de golpe").
const toggleDebounceMillis = 450

// toggleDebounced reports whether a toggle at nowMillis must be ignored
// because the previous accepted toggle is still inside the debounce window.
// A zero last time (never toggled) never debounces.
func toggleDebounced(lastMillis, nowMillis int64) bool {
	if lastMillis <= 0 {
		return false
	}
	elapsed := nowMillis - lastMillis
	return elapsed >= 0 && elapsed < toggleDebounceMillis
}

// trayClickTracker folds the notify-icon mouse sequence. Windows reports a
// double-click as LEFTUP, DBLCLK, LEFTUP; toggling on both ups would open the
// panel and immediately close it again. The DBLCLK arms the tracker and the
// second up is swallowed, so one double-click is one toggle.
type trayClickTracker struct {
	ignoreUp bool
}

func (t *trayClickTracker) doubleClick() { t.ignoreUp = true }

// leftUp reports whether this up closes a single click that should toggle.
func (t *trayClickTracker) leftUp() bool {
	if t.ignoreUp {
		t.ignoreUp = false
		return false
	}
	return true
}
