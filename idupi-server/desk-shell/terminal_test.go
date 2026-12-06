package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"reflect"
	"strings"
	"testing"
	"time"
)

var terminalTestNow = time.Date(2026, 12, 6, 12, 0, 0, 0, time.UTC)

func terminalAtState(state string) terminalRecord {
	return terminalRecord{State: state}
}

func TestAggregateTerminalStatePrecedence(t *testing.T) {
	tests := []struct {
		name  string
		items []terminalRecord
		want  terminalState
	}{
		{name: "no terminals", want: terminalStateNone},
		{name: "idle", items: []terminalRecord{terminalAtState("idle")}, want: terminalStateIdle},
		{name: "finished outranks idle", items: []terminalRecord{terminalAtState("idle"), terminalAtState("finished")}, want: terminalStateFinished},
		{name: "working outranks finished", items: []terminalRecord{terminalAtState("finished"), terminalAtState("working"), terminalAtState("idle")}, want: terminalStateWorking},
		{name: "crashed outranks everything", items: []terminalRecord{terminalAtState("working"), terminalAtState("crashed"), terminalAtState("finished")}, want: terminalStateCrashed},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := aggregateTerminalState(tt.items, terminalTestNow); got != tt.want {
				t.Fatalf("aggregateTerminalState() = %v, want %v", got, tt.want)
			}
		})
	}
}

func TestTerminalStateFallbackMatchesDeskContract(t *testing.T) {
	alive := true
	dead := false
	zero := 0
	two := 2
	tests := []struct {
		name string
		item terminalRecord
		want terminalState
	}{
		{name: "explicit state wins", item: terminalRecord{State: "working", Alive: &dead, ExitCode: &zero}, want: terminalStateWorking},
		{name: "clean exit", item: terminalRecord{Alive: &dead, ExitCode: &zero}, want: terminalStateFinished},
		{name: "nonzero exit", item: terminalRecord{Alive: &dead, ExitCode: &two}, want: terminalStateCrashed},
		{name: "exit error", item: terminalRecord{Alive: &dead, ExitCode: &zero, Error: "failed"}, want: terminalStateCrashed},
		{name: "recent activity", item: terminalRecord{Alive: &alive, LastActivityAt: "2026-12-06T11:59:56Z"}, want: terminalStateWorking},
		{name: "old activity", item: terminalRecord{Alive: &alive, LastActivityAt: "2026-12-06T11:59:40Z"}, want: terminalStateIdle},
		{name: "missing activity", item: terminalRecord{Alive: &alive}, want: terminalStateIdle},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := terminalStateOf(tt.item, terminalTestNow); got != tt.want {
				t.Fatalf("terminalStateOf() = %v, want %v", got, tt.want)
			}
		})
	}
}

func TestClassifyTerminalFrame(t *testing.T) {
	tests := []struct {
		name      string
		frame     sseFrame
		want      []terminalRecord
		wantOK    bool
		wantState terminalState
	}{
		{
			name:      "snapshot terminals",
			frame:     sseFrame{Event: "snapshot", Data: `{"terminals":[{"id":"pty-1","state":"working"},{"id":"pty-2","state":"finished"}],"settings":{}}`},
			want:      []terminalRecord{{State: "working"}, {State: "finished"}},
			wantOK:    true,
			wantState: terminalStateWorking,
		},
		{
			name:      "terminals event",
			frame:     sseFrame{Event: "terminals", Data: `{"terminals":[{"id":"pty-1","state":"crashed"}]}`},
			want:      []terminalRecord{{State: "crashed"}},
			wantOK:    true,
			wantState: terminalStateCrashed,
		},
		{name: "event name is tolerant", frame: sseFrame{Event: " Terminals ", Data: `{"terminals":[]}`}, want: []terminalRecord{}, wantOK: true, wantState: terminalStateNone},
		{name: "unrelated event", frame: sseFrame{Event: "turn", Data: `{"terminals":[]}`}},
		{name: "malformed payload", frame: sseFrame{Event: "terminals", Data: `not json`}},
		{name: "missing list", frame: sseFrame{Event: "snapshot", Data: `{"settings":{}}`}},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got, ok := classifyTerminalFrame(tt.frame)
			if ok != tt.wantOK {
				t.Fatalf("classifyTerminalFrame() ok = %v, want %v", ok, tt.wantOK)
			}
			if !reflect.DeepEqual(got, tt.want) {
				t.Fatalf("classifyTerminalFrame() = %#v, want %#v", got, tt.want)
			}
			if ok && aggregateTerminalState(got, terminalTestNow) != tt.wantState {
				t.Fatalf("aggregate = %v, want %v", aggregateTerminalState(got, terminalTestNow), tt.wantState)
			}
		})
	}
}

func TestTerminalStreamFramesParseSnapshotAndUpdates(t *testing.T) {
	stream := "event: snapshot\n" +
		"data: {\"terminals\":[{\"id\":\"pty-1\",\"state\":\"idle\"}]}\n\n" +
		"event: terminals\r\n" +
		"data: {\"terminals\":[{\"id\":\"pty-1\",\"state\":\"working\"}]}\r\n\r\n"
	var states []terminalState
	if err := readSSE(strings.NewReader(stream), func(f sseFrame) error {
		items, ok := classifyTerminalFrame(f)
		if !ok {
			t.Fatalf("terminal frame was not classified: %+v", f)
		}
		states = append(states, aggregateTerminalState(items, terminalTestNow))
		return nil
	}); err != nil {
		t.Fatalf("readSSE: %v", err)
	}
	if !reflect.DeepEqual(states, []terminalState{terminalStateIdle, terminalStateWorking}) {
		t.Fatalf("states = %v, want idle then working", states)
	}
}

func TestParseTerminalListRejectsInvalidBodies(t *testing.T) {
	if _, err := parseTerminalList([]byte(`{"settings":{}}`)); err == nil {
		t.Fatal("a body without terminals was accepted")
	}
	if _, err := parseTerminalList([]byte(`not json`)); err == nil {
		t.Fatal("malformed JSON was accepted")
	}
	items, err := parseTerminalList([]byte(`{"terminals":[{"id":"pty-1","state":"finished"}]}`))
	if err != nil {
		t.Fatalf("parseTerminalList: %v", err)
	}
	if len(items) != 1 || items[0].State != "finished" {
		t.Fatalf("items = %#v", items)
	}
}

func TestTerminalClientSendsToken(t *testing.T) {
	var gotAuth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		gotAuth = r.Header.Get("Authorization")
		if r.URL.Path != ptyTerminalsPath {
			t.Errorf("path = %q, want %q", r.URL.Path, ptyTerminalsPath)
		}
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"terminals":[{"id":"pty-1","state":"working"}]}`))
	}))
	defer srv.Close()

	client := newDeskSignalClient(srv.URL, func() string { return "sekret" })
	items, err := client.terminals(context.Background())
	if err != nil {
		t.Fatalf("terminals: %v", err)
	}
	if gotAuth != "Bearer sekret" {
		t.Fatalf("Authorization = %q", gotAuth)
	}
	if len(items) != 1 || items[0].State != "working" {
		t.Fatalf("items = %#v", items)
	}
}
