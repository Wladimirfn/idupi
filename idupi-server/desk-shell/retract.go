package main

import (
	"sync"
	"time"
)

// Panel auto-retract (R10): while the desk agent drives the PC, an open panel
// merges back into the bubble so the screen is free; when the computer session
// ends, a panel the shell hid by itself returns with the cell-open animation.
//
// The rules live in a pure state machine (retractModel) fed with the desk
// stream's `computer` events, the turn-end safety net and the owner's own panel
// actions. panelRetract owns the debounce timer and runs the two existing
// animation paths. Keeping the matrix free of Win32 lets retract/reopen, the
// manual-open override and the flap debounce be unit-tested without a window or
// a live server.

// retractDebounce is the flap window: a session that goes inactive and active
// again within this time must not bounce the panel out and back in.
const retractDebounce = 1500 * time.Millisecond

// retractBusyRetry bounds the retry while a cell-division transition owns the
// panel (~380 ms): the hide/show waits for it instead of being dropped.
const (
	retractBusyRetries = 6
	retractBusyRetry   = 120 * time.Millisecond
)

type retractAction int

const (
	retractNothing retractAction = iota
	retractHide                  // merge the open panel into the bubble
	retractShow                  // bring an auto-retracted panel back
)

// retractModel is the pure decision state. The zero value is "idle": no
// session, nothing retracted, no override and no pending reopen.
//
// A hide is a two-phase fact: computerActive only decides to hide, and the
// shell records that the hide really landed (hideApplied) or found nothing to
// hide (hideMissed). Booking the reopen in the same breath as the decision
// would resurrect a panel the owner had already closed when the session ended.
type retractModel struct {
	session   bool      // a computer session is active
	retracted bool      // the shell hid a visible panel for this session
	override  bool      // the owner's manual choice owns this session
	reopenAt  time.Time // when a deferred reopen fires (zero = none)
	ownerAt   time.Time // when the owner last toggled the panel by hand
}

// ownerRecent reports whether the owner toggled the panel inside the flap
// window. A session that starts right after a manual toggle must respect that
// choice: the owner's open cannot collapse, and a panel they closed cannot
// reopen, just because the `computer` frame arrived a moment later.
func (m *retractModel) ownerRecent(now time.Time) bool {
	return !m.ownerAt.IsZero() && now.Sub(m.ownerAt) < retractDebounce
}

// computerActive folds one `computer` event with active=true. open reports
// whether the panel is visible (or finishing an open animation). A genuine
// session start drops a stale owner override but keeps one taken inside the
// flap window; a repeated active=true (a reconnect snapshot) never re-hides a
// panel the owner reopened.
func (m *retractModel) computerActive(now time.Time, open bool) retractAction {
	starting := !m.session
	m.session = true
	if starting && !m.ownerRecent(now) {
		m.override = false
	}
	// A new session cancels any reopen the previous one scheduled.
	m.reopenAt = time.Time{}
	if !open || m.retracted || m.override {
		return retractNothing
	}
	return retractHide
}

// hideApplied records that the shell hid a visible panel for this session.
func (m *retractModel) hideApplied() {
	if m.session {
		m.retracted = true
	}
}

// hideMissed records that a decided hide found nothing to hide: the panel was
// already closing, hidden, or the owner took it back first. Nothing was
// retracted, so the session end must not reopen anything.
func (m *retractModel) hideMissed() {
	m.retracted = false
}

// computerInactive folds active=false: the session ended (turn done, error or
// abort). The reopen is deferred by retractDebounce so a flap cannot bounce the
// panel; a new active=true cancels it.
func (m *retractModel) computerInactive(now time.Time) retractAction {
	m.session = false
	if !m.retracted || m.override {
		// Nothing hidden, or the owner owns the panel now: no bookkeeping
		// survives the session.
		m.retracted = false
		m.reopenAt = time.Time{}
		return retractNothing
	}
	if m.reopenAt.IsZero() {
		m.reopenAt = now.Add(retractDebounce)
	}
	return retractNothing
}

// turnFinished is the safety net for a lost `computer` event: a session cannot
// outlive its turn, so a finished turn ends it.
func (m *retractModel) turnFinished(now time.Time) retractAction {
	if !m.session {
		return retractNothing
	}
	return m.computerInactive(now)
}

// ownerOpened records the owner showing the panel by hand. The shell stops
// fighting them: no re-hide for this session and no reopen of a panel that is
// already open. The override is set even before the shell has seen the session,
// so a `computer` frame already in flight cannot collapse that open.
func (m *retractModel) ownerOpened(now time.Time) {
	m.reopenAt = time.Time{}
	m.retracted = false
	m.override = true
	m.ownerAt = now
}

// ownerClosed records the owner hiding the panel by hand. A panel closed by the
// owner is never reopened for them when the session ends, even if the session
// starts while the close animation still plays.
func (m *retractModel) ownerClosed(now time.Time) {
	m.reopenAt = time.Time{}
	m.retracted = false
	m.override = true
	m.ownerAt = now
}

// tick fires a deferred reopen once its window elapsed.
func (m *retractModel) tick(now time.Time) retractAction {
	if m.reopenAt.IsZero() || now.Before(m.reopenAt) {
		return retractNothing
	}
	m.reopenAt = time.Time{}
	if !m.retracted {
		return retractNothing
	}
	m.retracted = false
	if m.override || m.session {
		return retractNothing
	}
	return retractShow
}

// allowed reports whether a decision taken earlier is still wanted. It is read
// while the action waits for a busy cell-division transition to finish, so a
// new session or an owner action cancels a stale hide/show.
func (m *retractModel) allowed(action retractAction) bool {
	switch action {
	case retractHide:
		// Nothing to hide once a hide already landed: a duplicate active frame
		// must not clear the retract that books the session-end reopen.
		return m.session && !m.override && !m.retracted
	case retractShow:
		return !m.session && !m.override && !m.retracted
	}
	return false
}

// deadline is the pending reopen instant, or the zero time.
func (m *retractModel) deadline() time.Time { return m.reopenAt }

// panelRetract wires the model to the shell: one debounce timer plus the two
// panel animation paths. Every entry point is safe to call from any goroutine
// (the stream watcher, the tray, the timer).
type panelRetract struct {
	app   *app
	mu    sync.Mutex
	model retractModel
	timer *time.Timer
}

func (r *panelRetract) computer(active bool) {
	r.mu.Lock()
	var action retractAction
	if active {
		action = r.model.computerActive(time.Now(), r.app.panelShownOrAnimating())
	} else {
		action = r.model.computerInactive(time.Now())
	}
	r.rescheduleLocked()
	r.mu.Unlock()
	r.apply(action)
}

func (r *panelRetract) turnFinished() {
	r.mu.Lock()
	action := r.model.turnFinished(time.Now())
	r.rescheduleLocked()
	r.mu.Unlock()
	r.apply(action)
}

// ownerToggle records an explicit owner show/hide of the panel.
func (r *panelRetract) ownerToggle(open bool) {
	now := time.Now()
	r.mu.Lock()
	if open {
		r.model.ownerOpened(now)
	} else {
		r.model.ownerClosed(now)
	}
	r.rescheduleLocked()
	r.mu.Unlock()
}

func (r *panelRetract) tick() {
	r.mu.Lock()
	action := r.model.tick(time.Now())
	r.timer = nil
	r.rescheduleLocked()
	r.mu.Unlock()
	r.apply(action)
}

func (r *panelRetract) stop() {
	r.mu.Lock()
	if r.timer != nil {
		r.timer.Stop()
		r.timer = nil
	}
	r.mu.Unlock()
}

// rescheduleLocked replaces the debounce timer with the model's current
// deadline. The caller holds r.mu.
func (r *panelRetract) rescheduleLocked() {
	if r.timer != nil {
		r.timer.Stop()
		r.timer = nil
	}
	deadline := r.model.deadline()
	if deadline.IsZero() {
		return
	}
	delay := time.Until(deadline)
	if delay < 0 {
		delay = 0
	}
	r.timer = time.AfterFunc(delay, r.tick)
}

// apply runs one decision. A cell-division transition was still moving when the
// decision arrived: retry briefly instead of dropping it. Only a busy cell is
// covered here — the panel's own open/close already serialize through cellBusy.
func (r *panelRetract) apply(action retractAction) {
	if action == retractNothing || r.app.panel == nil || r.app.quitting.Load() {
		return
	}
	if !r.app.cellBusy() {
		r.run(action)
		return
	}
	go func() {
		for attempt := 0; attempt < retractBusyRetries; attempt++ {
			select {
			case <-r.app.ctx.Done():
				return
			case <-time.After(retractBusyRetry):
			}
			r.mu.Lock()
			stillWanted := r.model.allowed(action)
			r.mu.Unlock()
			if !stillWanted {
				return
			}
			if r.app.cellBusy() {
				continue
			}
			r.run(action)
			return
		}
	}()
}

func (r *panelRetract) run(action retractAction) {
	// The decision may have waited for a busy transition; re-read it against
	// the model right before acting, so an owner toggle that landed meanwhile
	// wins.
	r.mu.Lock()
	wanted := r.model.allowed(action)
	r.mu.Unlock()
	if !wanted {
		return
	}
	a := r.app
	switch action {
	case retractHide:
		if a.panel.visibleNow() {
			a.logf("panel: se guarda mientras el agente usa la pantalla")
			r.recordHide(a.hidePanel())
			return
		}
		r.recordHide(false)
	case retractShow:
		if !a.panel.visibleNow() {
			a.logf("panel: vuelve al terminar el control de la PC")
			a.showPanel()
		}
	}
}

// recordHide tells the model whether the decided hide actually sent a visible
// panel away. A hide that found nothing must not be reopened at session end.
func (r *panelRetract) recordHide(hidden bool) {
	r.mu.Lock()
	if hidden {
		r.model.hideApplied()
	} else {
		r.model.hideMissed()
	}
	r.mu.Unlock()
}
