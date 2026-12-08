package main

import (
	"strings"
	"time"
)

// Panel load watchdog (R6): navigating to /desk is only half the job. The page
// must also come up and report itself ready; when the server was still booting
// WebView2 paints a dark empty page and never asks again on its own. The shell
// therefore expects a `ready` handshake after every navigation to /desk and
// re-navigates with a bounded backoff until it arrives.
//
// The decisions live in panelLoadWatch, a pure state machine fed with the
// navigation and ready events. The panel owns the timer and the WebView calls,
// so the backoff, the give-up condition on an offline server and the server
// boot-id comparison are unit-tested without a window or a live server.

const (
	// panelReadyWait is the first, shortest window a navigation gets to prove
	// the page rendered.
	panelReadyWait = 6 * time.Second
	// panelReadyRetryMax caps the backoff: after the first few retries the
	// shell keeps trying every 30 s while the server stays online.
	panelReadyRetryMax = 30 * time.Second
	// panelBootMaxLen bounds the boot id the page may report. A real one is a
	// UUID, so anything longer is malformed and ignored.
	panelBootMaxLen = 128
)

// panelReadyBackoff is the wait before each retry, indexed by retry number
// (1-based). The final step repeats forever.
var panelReadyBackoff = [...]time.Duration{
	panelReadyWait,
	10 * time.Second,
	15 * time.Second,
	panelReadyRetryMax,
}

// panelRetryDelay is the wait before retry number `attempt` (1-based). Attempt
// zero and negatives are treated as the first retry, and attempts past the
// table keep the final 30 s step.
func panelRetryDelay(attempt int) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	if attempt > len(panelReadyBackoff) {
		return panelReadyBackoff[len(panelReadyBackoff)-1]
	}
	return panelReadyBackoff[attempt-1]
}

// panelBootChanged reports whether the page's reported server boot id is
// replaced by a different one. An empty side never counts: before the page
// reports its first boot there is nothing to compare, and a snapshot without a
// boot id says nothing about a restart.
func panelBootChanged(reported, next string) bool {
	reported = strings.TrimSpace(reported)
	next = strings.TrimSpace(next)
	return reported != "" && next != "" && reported != next
}

// panelLoadWatch is the watchdog state for the current panel document. The zero
// value is idle: nothing awaited.
type panelLoadWatch struct {
	waiting bool // a ready handshake is outstanding
	attempt int  // navigations since the last ready (1 = first try)
}

// navigated arms the watch after a Navigate to /desk and returns how long the
// page gets before the shell retries.
func (w *panelLoadWatch) navigated() time.Duration {
	w.waiting = true
	w.attempt++
	return panelRetryDelay(w.attempt)
}

// ready records the handshake: the page proved it rendered, so the watch and
// the retry count reset.
func (w *panelLoadWatch) ready() {
	w.waiting = false
	w.attempt = 0
}

// standby disarms the watch without a handshake, for when the panel left /desk
// for the local offline page: there is nothing to wait for there.
func (w *panelLoadWatch) standby() {
	w.waiting = false
}

// expired reports whether an armed watch ran out of time while the server was
// online, meaning the panel must navigate again. Offline the shell shows its own
// page, so no retry is due.
func (w *panelLoadWatch) expired(online bool) bool {
	return w.waiting && online
}
