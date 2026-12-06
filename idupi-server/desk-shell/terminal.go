package main

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
	"time"
)

// Terminal state for the native drawer tab. The server returns complete lists
// both from GET /api/v1/pty and from the desk stream, so every update replaces
// the previous aggregate instead of trying to merge individual process events.
// Terminal titles, commands and output never enter this model or the log.

const ptyTerminalsPath = "/api/v1/pty"

type terminalState int

const (
	terminalStateNone terminalState = iota
	terminalStateIdle
	terminalStateFinished
	terminalStateWorking
	terminalStateCrashed
)

func (s terminalState) String() string {
	switch s {
	case terminalStateIdle:
		return "idle"
	case terminalStateFinished:
		return "finished"
	case terminalStateWorking:
		return "working"
	case terminalStateCrashed:
		return "crashed"
	default:
		return "none"
	}
}

// terminalRecord is the small, privacy-safe subset of a PTY list item the tab
// needs. Optional fields preserve the web client's fallback for older servers.
type terminalRecord struct {
	State          string `json:"state"`
	Alive          *bool  `json:"alive"`
	ExitCode       *int   `json:"exitCode"`
	Error          any    `json:"error"`
	LastActivityAt string `json:"lastActivityAt"`
}

type terminalListPayload struct {
	Terminals *[]terminalRecord `json:"terminals"`
}

// parseTerminalList reads GET /api/v1/pty. A missing list is an error rather
// than an empty terminal set: an unrelated or changed response must not erase a
// valid light the stream already supplied.
func parseTerminalList(body []byte) ([]terminalRecord, error) {
	var payload terminalListPayload
	if err := json.Unmarshal(body, &payload); err != nil {
		return nil, err
	}
	if payload.Terminals == nil {
		return nil, errors.New("desk signals: respuesta sin terminales")
	}
	return *payload.Terminals, nil
}

// classifyTerminalFrame accepts only the two authoritative stream shapes:
// snapshot.terminals and the terminals event's own terminals list. Malformed or
// unrelated frames are ignored and leave the current aggregate untouched.
func classifyTerminalFrame(f sseFrame) ([]terminalRecord, bool) {
	event := strings.ToLower(strings.TrimSpace(f.Event))
	if event != "snapshot" && event != "terminals" {
		return nil, false
	}
	var payload terminalListPayload
	if err := json.Unmarshal([]byte(f.Data), &payload); err != nil || payload.Terminals == nil {
		return nil, false
	}
	return *payload.Terminals, true
}

// terminalStateOf mirrors web/desk/ui-state.mjs. Explicit server state wins;
// older payloads fall back to alive/exit and the eight-second activity window.
func terminalStateOf(item terminalRecord, now time.Time) terminalState {
	switch strings.ToLower(strings.TrimSpace(item.State)) {
	case "working":
		return terminalStateWorking
	case "idle":
		return terminalStateIdle
	case "finished":
		return terminalStateFinished
	case "crashed":
		return terminalStateCrashed
	}
	if item.Alive != nil && !*item.Alive {
		if terminalErrorTruth(item.Error) || (item.ExitCode != nil && *item.ExitCode != 0) {
			return terminalStateCrashed
		}
		return terminalStateFinished
	}
	activity, err := time.Parse(time.RFC3339, item.LastActivityAt)
	if err == nil && now.Sub(activity) < 8*time.Second {
		return terminalStateWorking
	}
	return terminalStateIdle
}

// terminalErrorTruth follows the truthy values the web fallback checks. Empty
// arrays and objects are truthy in JavaScript, just as they are here.
func terminalErrorTruth(value any) bool {
	switch v := value.(type) {
	case nil:
		return false
	case bool:
		return v
	case string:
		return v != ""
	case float64:
		return v != 0
	default:
		return true
	}
}

// aggregateTerminalState applies the owner's precedence exactly: a crash wins,
// then active work, a clean finish, and finally idle. No terminals is distinct
// so the renderer can use the quiet grey light.
func aggregateTerminalState(items []terminalRecord, now time.Time) terminalState {
	if len(items) == 0 {
		return terminalStateNone
	}
	aggregate := terminalStateIdle
	for _, item := range items {
		switch terminalStateOf(item, now) {
		case terminalStateCrashed:
			return terminalStateCrashed
		case terminalStateWorking:
			aggregate = terminalStateWorking
		case terminalStateFinished:
			if aggregate != terminalStateWorking {
				aggregate = terminalStateFinished
			}
		}
	}
	return aggregate
}

// terminalSummary is safe to log: kinds and counts only.
type terminalSummary struct {
	Total    int
	Idle     int
	Finished int
	Working  int
	Crashed  int
	State    terminalState
}

func summarizeTerminals(items []terminalRecord, now time.Time) terminalSummary {
	summary := terminalSummary{Total: len(items), State: aggregateTerminalState(items, now)}
	for _, item := range items {
		switch terminalStateOf(item, now) {
		case terminalStateWorking:
			summary.Working++
		case terminalStateFinished:
			summary.Finished++
		case terminalStateCrashed:
			summary.Crashed++
		default:
			summary.Idle++
		}
	}
	return summary
}

// terminals fetches the current list with the same per-request bearer token as
// the other desk clients. The token is never retained or logged.
func (c *deskSignalClient) terminals(ctx context.Context) ([]terminalRecord, error) {
	body, err := c.get(ctx, ptyTerminalsPath)
	if err != nil {
		return nil, err
	}
	return parseTerminalList(body)
}
