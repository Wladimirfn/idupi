package main

import (
	"encoding/json"
	"strings"
	"testing"
	"time"
)

func TestClassifyTurnFinishOnlyAnnouncesDoneAndFailedWhenHidden(t *testing.T) {
	cases := []struct {
		name       string
		frame      sseFrame
		visible    bool
		wantOn     bool
		wantID     string
		wantResult string
	}{
		{
			name:       "done while hidden",
			frame:      sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-0123456789ab","status":"done"}}`},
			wantOn:     true,
			wantID:     "dst-0123456789ab",
			wantResult: "done",
		},
		{
			name:       "failed while hidden",
			frame:      sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-abcdefabcdef","status":"failed"}}`},
			wantOn:     true,
			wantID:     "dst-abcdefabcdef",
			wantResult: "failed",
		},
		{
			name:  "done with panel visible",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-0123456789ab","status":"done"}}`},
			visible: true,
		},
		{
			name:  "cancelled is never announced",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-0123456789ab","status":"cancelled"}}`},
		},
		{
			name:  "queued is not a finish",
			frame: sseFrame{Event: "turn", Data: `{"turn":{"id":"dst-0123456789ab","status":"queued"}}`},
		},
		{
			name:  "running is not a finish",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-0123456789ab","status":"running"}}`},
		},
		{
			name:  "missing id",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"status":"done"}}`},
		},
		{
			name:  "unsafe id",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"../secrets","status":"done"}}`},
		},
		{
			name:  "malformed payload",
			frame: sseFrame{Event: "turn_finished", Data: `{`},
		},
		{
			name:  "other event",
			frame: sseFrame{Event: "notification", Data: `{"turn":{"id":"dst-0123456789ab","status":"done"}}`},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			got := classifyTurnFinish(tc.frame, tc.visible)
			if got.Announce != tc.wantOn || got.ID != tc.wantID || got.Outcome != tc.wantResult {
				t.Fatalf("classify = %+v, want announce=%v id=%q outcome=%q", got, tc.wantOn, tc.wantID, tc.wantResult)
			}
		})
	}
}

func TestClassifyNotificationForPanelKeepsBadgeAndAddsTurnFinish(t *testing.T) {
	frame := sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"dst-0123456789ab","status":"failed"}}`}
	got := classifyNotificationForPanel(frame, false)
	if got.IsNotification {
		t.Error("a turn finish is not an unread notification")
	}
	if !got.TurnFinish.Announce || got.TurnFinish.Outcome != "failed" {
		t.Fatalf("turn finish = %+v", got.TurnFinish)
	}
	visible := classifyNotificationForPanel(frame, true)
	if visible.TurnFinish.Announce {
		t.Error("a visible panel must suppress the announcement")
	}
}

func TestClassifySnapshotTurnHydratesWorkingState(t *testing.T) {
	cases := []struct {
		name       string
		frame      sseFrame
		wantWork   bool
		wantParsed bool
	}{
		{
			name:       "running active turn",
			frame:      sseFrame{Event: "snapshot", Data: `{"activeTurn":{"id":"dst-1","status":"running"}}`},
			wantWork:   true,
			wantParsed: true,
		},
		{
			name:       "queued active turn",
			frame:      sseFrame{Event: "snapshot", Data: `{"activeTurn":{"status":"queued"}}`},
			wantWork:   true,
			wantParsed: true,
		},
		{
			name:       "no active turn",
			frame:      sseFrame{Event: "snapshot", Data: `{"activeTurn":null}`},
			wantParsed: true,
		},
		{
			name:       "finished active turn is idle",
			frame:      sseFrame{Event: "snapshot", Data: `{"activeTurn":{"status":"done"}}`},
			wantParsed: true,
		},
		{
			name:  "snapshot without activeTurn field",
			frame: sseFrame{Event: "snapshot", Data: `{"trust":{}}`},
		},
		{
			name:  "other event",
			frame: sseFrame{Event: "turn", Data: `{"activeTurn":{"status":"running"}}`},
		},
		{
			name:  "malformed payload",
			frame: sseFrame{Event: "snapshot", Data: `{`},
		},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			work, parsed := classifySnapshotTurn(tc.frame)
			if work != tc.wantWork || parsed != tc.wantParsed {
				t.Fatalf("classify = (%v,%v), want (%v,%v)", work, parsed, tc.wantWork, tc.wantParsed)
			}
		})
	}
}

func TestTurnNoticeGraceCancelAndSingleSlot(t *testing.T) {
	start := time.Date(2026, 12, 17, 11, 0, 0, 0, time.UTC)
	var n turnNotice
	if !n.queue("dst-0123456789ab", start) {
		t.Fatal("first queue should succeed")
	}
	if n.queue("dst-abcdefabcdef", start.Add(100*time.Millisecond)) {
		t.Fatal("a pending announcement must not be replaced by another finish")
	}
	if n.due(start.Add(turnNoticeGrace - time.Millisecond)) {
		t.Fatal("announced before the grace elapsed")
	}
	if !n.due(start.Add(turnNoticeGrace)) {
		t.Fatal("not announced when the grace elapsed")
	}
	if !n.cancel() || n.ID != "" || !n.At.IsZero() {
		t.Fatalf("cancel left state %+v", n)
	}
	if n.due(start.Add(time.Hour)) {
		t.Fatal("a cancelled notice is never due")
	}
}

func TestTurnNoticeCopyIsGenericAndNeverCarriesAnswerText(t *testing.T) {
	for _, outcome := range []string{"done", "failed"} {
		text := turnNoticeText(outcome)
		if text == "" {
			t.Fatalf("empty copy for %s", outcome)
		}
		if strings.Contains(text, "/") || strings.Contains(text, "\\") || strings.Contains(text, "Error:") {
			t.Errorf("copy leaked a path or raw error: %q", text)
		}
		if strings.Contains(strings.ToLower(text), "answer") || strings.Contains(text, "Respuesta:") {
			t.Errorf("copy carried answer content: %q", text)
		}
	}
}

func TestDeskNavigationURLForTurnKeepsTokenFragment(t *testing.T) {
	got := deskNavigationURLForTurn("http://127.0.0.1:8788/desk", "a b&c", "dst-0123456789ab")
	want := "http://127.0.0.1:8788/desk#token=a+b%26c&turn=dst-0123456789ab"
	if got != want {
		t.Fatalf("URL = %q, want %q", got, want)
	}
	if got := deskNavigationURLForTurn("http://x/desk", "", "dst-1"); got != "http://x/desk#turn=dst-1" {
		t.Fatalf("tokenless URL = %q", got)
	}
	if got := deskNavigationURLForTurn("http://x/desk", "t", ""); got != "http://x/desk#token=t" {
		t.Fatalf("empty turn URL = %q", got)
	}
}

func TestDeskStateStillPersistsOnlyGeometry(t *testing.T) {
	data, err := json.Marshal(deskState{Version: currentStateVersion, Bubble: rect{X: 1, Y: 2, W: 3, H: 4}})
	if err != nil {
		t.Fatal(err)
	}
	var payload map[string]json.RawMessage
	if err := json.Unmarshal(data, &payload); err != nil {
		t.Fatal(err)
	}
	for _, key := range []string{"version", "bubble", "panel", "monitor"} {
		if _, ok := payload[key]; !ok {
			t.Errorf("missing placement key %q", key)
		}
	}
	if len(payload) != 4 {
		t.Fatalf("state carried non-geometry fields: %s", data)
	}
}
