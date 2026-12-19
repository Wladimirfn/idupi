package main

import (
	"bufio"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strconv"
	"strings"
	"time"
)

const (
	deskStreamPath      = "/api/v1/desk/stream"
	deskAttachmentsPath = "/api/v1/desk/attachments"
)

// sseFrame is one dispatched Server-Sent Event.
type sseFrame struct {
	Event string
	Data  string
}

// notificationHint is what the bubble needs from one SSE frame: whether it is a
// notification and, when the server volunteers one, the authoritative unread
// count.
type notificationHint struct {
	IsNotification bool
	Unread         int
	HasUnread      bool
	TurnFinish     turnFinishHint
}

// readSSE parses an SSE stream and calls emit for every complete event. It
// returns when the stream ends or emit returns an error.
func readSSE(r io.Reader, emit func(sseFrame) error) error {
	br := bufio.NewReaderSize(r, 32*1024)
	var event, data strings.Builder
	for {
		line, err := br.ReadString('\n')
		if len(line) > 0 {
			line = strings.TrimSuffix(line, "\n")
			line = strings.TrimSuffix(line, "\r")
			if line == "" {
				if event.Len() > 0 || data.Len() > 0 {
					frame := sseFrame{Event: event.String(), Data: strings.TrimSuffix(data.String(), "\n")}
					event.Reset()
					data.Reset()
					if emitErr := emit(frame); emitErr != nil {
						return emitErr
					}
				}
			} else if !strings.HasPrefix(line, ":") {
				field, value := line, ""
				if idx := strings.IndexByte(line, ':'); idx >= 0 {
					field = line[:idx]
					value = strings.TrimPrefix(line[idx+1:], " ")
				}
				switch field {
				case "event":
					event.Reset()
					event.WriteString(value)
				case "data":
					data.WriteString(value)
					data.WriteString("\n")
				}
			}
		}
		if err != nil {
			if errors.Is(err, io.EOF) {
				if event.Len() > 0 || data.Len() > 0 {
					return emit(sseFrame{Event: event.String(), Data: strings.TrimSuffix(data.String(), "\n")})
				}
				return nil
			}
			return err
		}
	}
}

// classifyNotification decides whether an event belongs in the unread badge.
// The server contract is "desk notifications arrive on the desk stream"; the
// exact event name is allowed to evolve, so the check is tolerant: the event
// name or the payload's type/kind containing "notification", plus the inbox
// aliases. A numeric unread/unreadCount field, when present, wins over a plain
// increment. All copies are compared lowercased and never logged.
func classifyNotification(f sseFrame) notificationHint {
	var hint notificationHint
	event := strings.ToLower(strings.TrimSpace(f.Event))
	if isNotificationName(event) {
		hint.IsNotification = true
	}

	var payload map[string]any
	if err := json.Unmarshal([]byte(f.Data), &payload); err == nil {
		for _, key := range []string{"type", "kind", "event"} {
			if raw, ok := payload[key].(string); ok && isNotificationName(strings.ToLower(raw)) {
				hint.IsNotification = true
			}
		}
		for _, key := range []string{"unread", "unreadCount", "unread_count"} {
			if n, ok := number(payload[key]); ok {
				hint.IsNotification = true
				hint.Unread = n
				hint.HasUnread = true
				break
			}
		}
	}
	return hint
}

func isNotificationName(name string) bool {
	name = strings.TrimSpace(name)
	if name == "" {
		return false
	}
	switch name {
	case "inbox", "inbox-item", "inbox_item":
		return true
	}
	// "notification_removed" (G4a) means one fewer, never a new unread item.
	if strings.Contains(name, "removed") || strings.Contains(name, "resolved") {
		return false
	}
	return strings.Contains(name, "notification")
}

// classifyComputer reads the desk computer-control state from a `computer`
// event ({active: bool}) or a fresh snapshot (computer.active). It never logs
// the payload: it only carries the boolean.
func classifyComputer(f sseFrame) (active bool, ok bool) {
	event := strings.ToLower(strings.TrimSpace(f.Event))
	if event != "computer" && event != "snapshot" {
		return false, false
	}
	var payload map[string]any
	if err := json.Unmarshal([]byte(f.Data), &payload); err != nil {
		return false, false
	}
	if event == "snapshot" {
		computer, isMap := payload["computer"].(map[string]any)
		if !isMap {
			return false, false
		}
		value, isBool := computer["active"].(bool)
		return value, isBool
	}
	value, isBool := payload["active"].(bool)
	return value, isBool
}

// classifyComputerPointer reads the agent pointer target from a `computer`
// event ({active, x, y} in physical desktop pixels). ok is false unless the
// event carries a usable point; active rides along so a hide needs no extra
// frame. Coordinates are never logged.
func classifyComputerPointer(f sseFrame) (x, y int32, active bool, ok bool) {
	event := strings.ToLower(strings.TrimSpace(f.Event))
	if event != "computer" {
		return 0, 0, false, false
	}
	var payload map[string]any
	if err := json.Unmarshal([]byte(f.Data), &payload); err != nil {
		return 0, 0, false, false
	}
	xv, hasX := payload["x"].(float64)
	yv, hasY := payload["y"].(float64)
	if !hasX || !hasY {
		return 0, 0, false, false
	}
	value, _ := payload["active"].(bool)
	return int32(xv), int32(yv), value, true
}

func number(v any) (int, bool) {
	switch n := v.(type) {
	case float64:
		if n >= 0 {
			return int(n), true
		}
	case int:
		if n >= 0 {
			return n, true
		}
	case json.Number:
		if parsed, err := n.Int64(); err == nil && parsed >= 0 {
			return int(parsed), true
		}
	case string:
		if parsed, err := strconv.Atoi(strings.TrimSpace(n)); err == nil && parsed >= 0 {
			return parsed, true
		}
	}
	return 0, false
}

// sseConnState is reported when the stream connects or fails, so the bubble can
// show the offline/unauthorized dot without guessing.
type sseConnState int

const (
	sseConnected sseConnState = iota
	sseUnauthorized
	sseDisconnected
)

var errSSEUnauthorized = errors.New("desk stream: no autorizado")

// sseClient owns the long-lived notification stream. The bearer token is read
// per connection, never stored in a log line.
type sseClient struct {
	baseURL   string
	token     func() string
	transport http.RoundTripper
}

// stream runs one connection attempt. It blocks until the stream ends, the
// context is cancelled, or a frame handler fails.
func (c *sseClient) stream(ctx context.Context, onFrame func(sseFrame), onState func(sseConnState)) error {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+deskStreamPath, nil)
	if err != nil {
		return err
	}
	req.Header.Set("Accept", "text/event-stream")
	req.Header.Set("Cache-Control", "no-cache")
	if token := c.token(); token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}

	client := &http.Client{Transport: c.transport}
	// No client timeout: an SSE stream is expected to stay open. The context
	// closes the body to unblock the reader on shutdown.
	client.Timeout = 0
	resp, err := client.Do(req)
	if err != nil {
		onState(sseDisconnected)
		return err
	}
	defer resp.Body.Close()

	if resp.StatusCode == http.StatusUnauthorized || resp.StatusCode == http.StatusForbidden {
		onState(sseUnauthorized)
		return errSSEUnauthorized
	}
	if resp.StatusCode != http.StatusOK {
		onState(sseDisconnected)
		return fmt.Errorf("desk stream: HTTP %d", resp.StatusCode)
	}
	onState(sseConnected)

	done := make(chan struct{})
	defer close(done)
	go func() {
		select {
		case <-ctx.Done():
			resp.Body.Close()
		case <-done:
		}
	}()

	err = readSSE(resp.Body, func(f sseFrame) error {
		onFrame(f)
		return nil
	})
	if err != nil && ctx.Err() == nil {
		onState(sseDisconnected)
	}
	return err
}

// streamRetryDelay gives the reconnect loop a bounded exponential backoff.
func streamRetryDelay(attempt int) time.Duration {
	if attempt < 1 {
		attempt = 1
	}
	if attempt > 5 {
		attempt = 5
	}
	return time.Duration(attempt) * 2 * time.Second
}
