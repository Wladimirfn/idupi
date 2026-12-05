package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
	"time"
)

func TestReadSSEParsesFrames(t *testing.T) {
	stream := ": comment\n" +
		"event: notification\n" +
		"data: {\"type\":\"notification\",\"unread\":3}\n" +
		"\n" +
		"data: first\n" +
		"data: second\n" +
		"\n" +
		"event: turn-delta\r\n" +
		"data: {\"text\":\"hi\"}\r\n" +
		"\r\n"

	var frames []sseFrame
	err := readSSE(strings.NewReader(stream), func(f sseFrame) error {
		frames = append(frames, f)
		return nil
	})
	if err != nil {
		t.Fatalf("readSSE: %v", err)
	}
	if len(frames) != 3 {
		t.Fatalf("frames = %d, want 3: %+v", len(frames), frames)
	}
	if frames[0].Event != "notification" || !strings.Contains(frames[0].Data, "\"unread\":3") {
		t.Errorf("frame 0 = %+v", frames[0])
	}
	if frames[1].Event != "" || frames[1].Data != "first\nsecond" {
		t.Errorf("frame 1 = %+v", frames[1])
	}
	if frames[2].Event != "turn-delta" {
		t.Errorf("frame 2 = %+v", frames[2])
	}
}

func TestClassifyNotification(t *testing.T) {
	cases := []struct {
		name       string
		frame      sseFrame
		wantNotify bool
		wantUnread int
		wantHas    bool
	}{
		{"turn delta is not a notification", sseFrame{Event: "turn-delta", Data: `{"text":"hola"}`}, false, 0, false},
		{"notification event", sseFrame{Event: "notification", Data: `{"app":"WhatsApp"}`}, true, 0, false},
		{"inbox alias", sseFrame{Event: "inbox_item", Data: `{}`}, true, 0, false},
		{"type in payload", sseFrame{Event: "desk", Data: `{"type":"notification","id":"7"}`}, true, 0, false},
		{"authoritative unread", sseFrame{Event: "notification", Data: `{"unread":12}`}, true, 12, true},
		{"unreadCount and string", sseFrame{Event: "x", Data: `{"kind":"desk-notification","unreadCount":"5"}`}, true, 5, true},
		{"malformed data", sseFrame{Event: "notification", Data: `not json`}, true, 0, false},
		{"removed notification is not new", sseFrame{Event: "notification_removed", Data: `{"id":"7"}`}, false, 0, false},
		{"empty", sseFrame{}, false, 0, false},
	}
	for _, tc := range cases {
		got := classifyNotification(tc.frame)
		if got.IsNotification != tc.wantNotify {
			t.Errorf("%s: IsNotification = %v, want %v", tc.name, got.IsNotification, tc.wantNotify)
		}
		if got.HasUnread != tc.wantHas || (tc.wantHas && got.Unread != tc.wantUnread) {
			t.Errorf("%s: unread = %d/%v, want %d/%v", tc.name, got.Unread, got.HasUnread, tc.wantUnread, tc.wantHas)
		}
	}
}

func TestStreamRetryDelayIsBounded(t *testing.T) {
	if d := streamRetryDelay(0); d != 2*time.Second {
		t.Errorf("attempt 0 = %v", d)
	}
	if d := streamRetryDelay(99); d != 10*time.Second {
		t.Errorf("attempt 99 = %v", d)
	}
}

func TestSSEClientSendsTokenAndReadsFrames(t *testing.T) {
	var gotAuth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		if r.URL.Path != deskStreamPath {
			t.Errorf("path = %q", r.URL.Path)
		}
		w.Header().Set("Content-Type", "text/event-stream")
		_, _ = w.Write([]byte("event: notification\ndata: {\"unread\":2}\n\n"))
	}))
	defer srv.Close()

	client := &sseClient{baseURL: srv.URL, token: func() string { return "sekret" }}
	var frames int
	err := client.stream(context.Background(), func(sseFrame) { frames++ }, func(sseConnState) {})
	if err != nil && !strings.Contains(err.Error(), "HTTP") {
		t.Fatalf("stream: %v", err)
	}
	if gotAuth != "Bearer sekret" {
		t.Errorf("Authorization = %q", gotAuth)
	}
	if frames != 1 {
		t.Errorf("frames = %d, want 1", frames)
	}
}

func TestSSEClientReportsUnauthorized(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusUnauthorized)
	}))
	defer srv.Close()
	client := &sseClient{baseURL: srv.URL, token: func() string { return "bad" }}
	var state sseConnState = sseConnected
	err := client.stream(context.Background(), func(sseFrame) {}, func(s sseConnState) { state = s })
	if err == nil {
		t.Fatal("expected an error")
	}
	if state != sseUnauthorized {
		t.Errorf("state = %v, want sseUnauthorized", state)
	}
}

func TestClassifyComputer(t *testing.T) {
	cases := []struct {
		name   string
		frame  sseFrame
		want   bool
		wantOK bool
	}{
		{"computer active", sseFrame{Event: "computer", Data: `{"active":true,"turnId":"dst-1"}`}, true, true},
		{"computer inactive", sseFrame{Event: "computer", Data: `{"active":false}`}, false, true},
		{"snapshot carries the state", sseFrame{Event: "snapshot", Data: `{"computer":{"active":true}}`}, true, true},
		{"snapshot without computer", sseFrame{Event: "snapshot", Data: `{"trust":{}}`}, false, false},
		{"other event", sseFrame{Event: "turn", Data: `{"active":true}`}, false, false},
		{"malformed", sseFrame{Event: "computer", Data: `not json`}, false, false},
		{"missing active", sseFrame{Event: "computer", Data: `{}`}, false, false},
	}
	for _, tc := range cases {
		got, ok := classifyComputer(tc.frame)
		if got != tc.want || ok != tc.wantOK {
			t.Errorf("%s: classifyComputer = (%v,%v), want (%v,%v)", tc.name, got, ok, tc.want, tc.wantOK)
		}
	}
}

func TestSetControllingUpdatesState(t *testing.T) {
	a := &app{}
	if a.isControlling() {
		t.Fatal("a fresh app is not controlling")
	}
	a.setControlling(true)
	if !a.isControlling() {
		t.Fatal("setControlling(true) did not stick")
	}
	a.setControlling(false)
	if a.isControlling() {
		t.Fatal("setControlling(false) did not clear")
	}
}
