package main

import (
	"testing"
	"time"
)

func TestPanelRetryDelay(t *testing.T) {
	want := []time.Duration{6 * time.Second, 10 * time.Second, 15 * time.Second, 30 * time.Second, 30 * time.Second}
	for i, d := range want {
		if got := panelRetryDelay(i + 1); got != d {
			t.Errorf("panelRetryDelay(%d) = %v, want %v", i+1, got, d)
		}
	}
	if got := panelRetryDelay(0); got != 6*time.Second {
		t.Errorf("panelRetryDelay(0) = %v, want 6s", got)
	}
	if got := panelRetryDelay(-3); got != 6*time.Second {
		t.Errorf("panelRetryDelay(-3) = %v, want 6s", got)
	}
	if got := panelRetryDelay(99); got != panelReadyRetryMax {
		t.Errorf("panelRetryDelay(99) = %v, want %v", got, panelReadyRetryMax)
	}
}

func TestPanelLoadWatchBackoff(t *testing.T) {
	var w panelLoadWatch
	if w.waiting {
		t.Fatal("zero value must be idle")
	}

	// First navigation waits 6 s.
	if got := w.navigated(); got != 6*time.Second {
		t.Fatalf("first navigation wait = %v", got)
	}
	if !w.waiting || w.attempt != 1 {
		t.Fatalf("after first navigation waiting=%t attempt=%d", w.waiting, w.attempt)
	}

	// A timeout while online asks for one retry; the next wait grows.
	if !w.expired(true) {
		t.Fatal("online timeout must request a retry")
	}
	if got := w.navigated(); got != 10*time.Second {
		t.Fatalf("second navigation wait = %v", got)
	}
	if got := w.navigated(); got != 15*time.Second {
		t.Fatalf("third navigation wait = %v", got)
	}
	if got := w.navigated(); got != 30*time.Second {
		t.Fatalf("fourth navigation wait = %v", got)
	}
	if got := w.navigated(); got != 30*time.Second {
		t.Fatalf("later navigation wait = %v", got)
	}

	// Offline there is nothing to retry: the shell shows its own page.
	if w.expired(false) {
		t.Fatal("offline timeout must not request a retry")
	}

	// A handshake ends the outage and resets the count, so the next outage
	// starts again from the short window.
	w.ready()
	if w.waiting || w.attempt != 0 {
		t.Fatalf("after ready waiting=%t attempt=%d", w.waiting, w.attempt)
	}
	if got := w.navigated(); got != 6*time.Second {
		t.Fatalf("wait after a successful load = %v", got)
	}

	// Leaving /desk for the offline page disarms without counting as success.
	w.standby()
	if w.waiting {
		t.Fatal("standby must disarm the watch")
	}
	if w.expired(true) {
		t.Fatal("a disarmed watch never times out")
	}
	if w.attempt != 1 {
		t.Fatalf("standby must not reset the attempt bookkeeping: %d", w.attempt)
	}
}

func TestPanelBootChanged(t *testing.T) {
	tests := []struct {
		name     string
		reported string
		next     string
		want     bool
	}{
		{"same boot", "boot-a", "boot-a", false},
		{"different boot", "boot-a", "boot-b", true},
		{"page has not reported yet", "", "boot-b", false},
		{"snapshot without boot", "boot-a", "", false},
		{"both empty", "", "", false},
		{"whitespace is trimmed", " boot-a ", "boot-a", false},
		{"whitespace around a change", " boot-a ", " boot-b ", true},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := panelBootChanged(tt.reported, tt.next); got != tt.want {
				t.Errorf("panelBootChanged(%q, %q) = %t, want %t", tt.reported, tt.next, got, tt.want)
			}
		})
	}
}
