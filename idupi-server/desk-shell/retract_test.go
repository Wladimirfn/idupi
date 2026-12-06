package main

import (
	"testing"
	"time"
)

func TestRetractHidesOnlyAnOpenPanelWhenTheSessionStarts(t *testing.T) {
	start := time.Unix(1_700_000_000, 0)

	var open retractModel
	if got := open.computerActive(start, true); got != retractHide {
		t.Fatalf("open panel: got %v, want retractHide", got)
	}
	if open.retracted {
		t.Fatal("the retract is not booked until the hide actually lands")
	}
	open.hideApplied()
	if !open.retracted {
		t.Fatal("a landed hide must be remembered as auto-retracted")
	}
	// A repeated active frame must not hide again nor clear the booked reopen.
	if got := open.computerActive(start.Add(time.Second), true); got != retractNothing {
		t.Fatalf("repeated active after the hide: got %v, want retractNothing", got)
	}
	if !open.retracted {
		t.Fatal("a duplicate active frame cleared the booked reopen")
	}

	var closed retractModel
	if got := closed.computerActive(start, false); got != retractNothing {
		t.Fatalf("closed panel: got %v, want retractNothing", got)
	}
	closed.hideMissed()
	if closed.retracted {
		t.Fatal("nothing was hidden, nothing may be retracted")
	}
}

// The owner clicked the bubble; the `computer` frame that starts a session was
// already in flight. The old model cleared the manual-open override on every
// session start, so the hide landed after the open animation and collapsed the
// panel the owner had just asked for.
func TestRetractOwnerOpenJustBeforeASessionStartIsNotHidden(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.ownerOpened(now)

	if got := m.computerActive(now.Add(200*time.Millisecond), true); got != retractNothing {
		t.Fatalf("the session start hid an open the owner just made: got %v, want retractNothing", got)
	}
	if m.retracted {
		t.Fatal("nothing was hidden, so nothing may be retracted")
	}
	// A reconnect snapshot repeats active=true: still no hide.
	if got := m.computerActive(now.Add(time.Second), true); got != retractNothing {
		t.Fatalf("a repeated active frame re-hid the owner's panel: got %v", got)
	}
	if got := m.computerInactive(now.Add(3 * time.Second)); got != retractNothing {
		t.Fatalf("session end after a manual open: got %v, want retractNothing", got)
	}
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("no reopen may be booked: got %v", got)
	}
}

// The override taken just before the session lasts for that session; the next
// session starts fresh, so R10 keeps working.
func TestRetractOwnerOverrideLastsOnlyForTheRacingSession(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.ownerOpened(now)
	m.computerActive(now.Add(200*time.Millisecond), true)

	if got := m.computerActive(now.Add(3*retractDebounce), true); got != retractNothing {
		t.Fatalf("a running session must keep the owner override: got %v", got)
	}
	m.computerInactive(now.Add(4 * retractDebounce))
	if got := m.computerActive(now.Add(5*retractDebounce), true); got != retractHide {
		t.Fatalf("a fresh session after the owner window must apply R10: got %v, want retractHide", got)
	}
}

func TestRetractOwnerOpenLongBeforeTheSessionStillHides(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.ownerOpened(now)
	if got := m.computerActive(now.Add(3*retractDebounce), true); got != retractHide {
		t.Fatalf("an old owner open must not suppress R10: got %v, want retractHide", got)
	}
}

// The session started while the owner's close animation was still playing. It
// counts as open, but the hide finds a window already going away: booking a
// retract would reopen it 1.5 s after the session ends.
func TestRetractHideThatFoundNothingDoesNotReopenAtSessionEnd(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	if got := m.computerActive(now, true); got != retractHide {
		t.Fatalf("session start during the close: got %v, want retractHide", got)
	}
	m.hideMissed()
	m.computerInactive(now.Add(time.Second))
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("a hide that found nothing must not reopen the panel: got %v", got)
	}
}

// A panel the owner closed by hand just before the session must stay closed.
func TestRetractOwnerCloseJustBeforeASessionStartIsNotReopened(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.ownerClosed(now)
	if got := m.computerActive(now.Add(200*time.Millisecond), true); got != retractNothing {
		t.Fatalf("the session start hid a panel the owner just closed: got %v", got)
	}
	m.computerInactive(now.Add(2 * time.Second))
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("a panel the owner closed must not reopen: got %v", got)
	}
}

func TestRetractNeverRehidesAfterTheOwnerReopensDuringTheSession(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	if got := m.computerActive(now, true); got != retractHide {
		t.Fatalf("session start: got %v, want retractHide", got)
	}
	m.hideApplied()
	m.ownerOpened(now.Add(time.Second))
	if got := m.computerActive(now.Add(2*time.Second), true); got != retractNothing {
		t.Fatalf("repeated active after a manual open: got %v, want retractNothing", got)
	}
	// The session ending must not reopen a panel the owner is holding.
	if got := m.computerInactive(now.Add(3 * time.Second)); got != retractNothing {
		t.Fatalf("session end after a manual open: got %v, want retractNothing", got)
	}
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("no reopen may remain pending, got %v", got)
	}
	// The next session starts fresh and hides again.
	if got := m.computerActive(now.Add(20*time.Second), true); got != retractHide {
		t.Fatalf("next session start: got %v, want retractHide", got)
	}
}

func TestRetractReopensAfterTheDebounceWindow(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.computerActive(now, true)
	m.hideApplied()

	if got := m.computerInactive(now.Add(time.Second)); got != retractNothing {
		t.Fatalf("session end: got %v, want retractNothing (deferred)", got)
	}
	if got := m.tick(now.Add(time.Second + retractDebounce - time.Millisecond)); got != retractNothing {
		t.Fatalf("before the debounce window: got %v, want retractNothing", got)
	}
	if got := m.tick(now.Add(time.Second + retractDebounce)); got != retractShow {
		t.Fatalf("at the debounce deadline: got %v, want retractShow", got)
	}
	if m.retracted || !m.deadline().IsZero() {
		t.Fatal("a reopen must clear the retract and the timer")
	}
	if got := m.tick(now.Add(30 * time.Second)); got != retractNothing {
		t.Fatalf("a second tick must do nothing, got %v", got)
	}
}

func TestRetractDebounceSwallowsAFlap(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.computerActive(now, true)
	m.hideApplied()

	m.computerInactive(now.Add(time.Second))
	if got := m.computerActive(now.Add(time.Second+time.Second), true); got != retractNothing {
		t.Fatalf("active again inside the window: got %v, want retractNothing", got)
	}
	if !m.deadline().IsZero() {
		t.Fatal("a new session must cancel the pending reopen")
	}
	if got := m.tick(now.Add(5 * time.Second)); got != retractNothing {
		t.Fatalf("no reopen may fire after the flap, got %v", got)
	}
	if !m.retracted {
		t.Fatal("the panel stays retracted for the still-running session")
	}
}

func TestRetractTurnFinishedEndsALostSession(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)

	var idle retractModel
	if got := idle.turnFinished(now); got != retractNothing {
		t.Fatalf("turn end without a session: got %v, want retractNothing", got)
	}

	var m retractModel
	m.computerActive(now, true)
	m.hideApplied()
	m.turnFinished(now.Add(time.Second))
	if got := m.tick(now.Add(time.Second + retractDebounce)); got != retractShow {
		t.Fatalf("turn end as the session's last word: got %v, want retractShow", got)
	}
}

func TestRetractOwnerOpenAfterTheSessionCancelsThePendingReopen(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.computerActive(now, true)
	m.hideApplied()
	m.computerInactive(now.Add(time.Second))

	m.ownerOpened(now.Add(2 * time.Second))
	if !m.deadline().IsZero() {
		t.Fatal("a manual open must cancel the pending reopen")
	}
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("no reopen may fire after the owner opened it, got %v", got)
	}
}

func TestRetractOwnerCloseDuringTheSessionSkipsTheReopen(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.computerActive(now, false)
	m.ownerClosed(now)
	if got := m.computerInactive(now.Add(time.Second)); got != retractNothing {
		t.Fatalf("session end after a manual close: got %v, want retractNothing", got)
	}
	if got := m.tick(now.Add(10 * time.Second)); got != retractNothing {
		t.Fatalf("a panel the owner closed must stay closed, got %v", got)
	}
}

func TestRetractAllowedDropsStaleDecisions(t *testing.T) {
	now := time.Unix(1_700_000_000, 0)
	var m retractModel
	m.computerActive(now, true)
	if !m.allowed(retractHide) {
		t.Fatal("a hide is wanted while the session runs and the owner has not overridden")
	}
	m.ownerOpened(now.Add(time.Second))
	if m.allowed(retractHide) {
		t.Fatal("a hide must be dropped after the owner opened the panel")
	}

	var reopen retractModel
	reopen.computerActive(now, true)
	reopen.hideApplied()
	reopen.computerInactive(now)
	if got := reopen.tick(now.Add(retractDebounce)); got != retractShow {
		t.Fatalf("tick: got %v, want retractShow", got)
	}
	if !reopen.allowed(retractShow) {
		t.Fatal("the reopen is still wanted right after the tick")
	}
	reopen.computerActive(now.Add(2*retractDebounce), true)
	if reopen.allowed(retractShow) {
		t.Fatal("a reopen must be dropped when a new session already started")
	}
}
