package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// Desk signals turn the server's stream and read-only endpoints into the few
// facts the bubble's liquid needs: is a turn running, is an approval waiting,
// and is trust mode on. Everything here is pure parsing plus one thin HTTP
// client, so the rules are tested without a window or a live server.
//
// Privacy: the payloads carry titles, commands and text. Only kinds, ids and
// booleans leave this file; nothing here is ever logged.

const (
	deskApprovalsPath = "/api/v1/desk/approvals"
	deskTrustPath     = "/api/v1/desk/trust"

	deskSignalMaxBody = 1 << 20 // 1 MB is far more than the two read endpoints return
)

type deskSignalKind int

const (
	deskSignalNone deskSignalKind = iota
	deskSignalTurn
	deskSignalApprovalPending
	deskSignalApprovalResolved
	deskSignalTrust
)

// deskSignal is the bubble-facing summary of one SSE frame.
type deskSignal struct {
	Kind         deskSignalKind
	Working      bool   // deskSignalTurn: the turn is running
	ApprovalID   string // deskSignalApprovalPending / deskSignalApprovalResolved
	TrustEnabled bool   // deskSignalTrust
}

// classifyDeskSignal maps a frame to a bubble signal. Unknown events and
// malformed payloads report deskSignalNone, which the caller ignores.
func classifyDeskSignal(f sseFrame) deskSignal {
	event := strings.ToLower(strings.TrimSpace(f.Event))
	switch event {
	case "turn", "turn_finished":
		payload := decodeObject(f.Data)
		turn, ok := payload["turn"].(map[string]any)
		if !ok {
			return deskSignal{}
		}
		status, ok := turn["status"].(string)
		if !ok {
			return deskSignal{}
		}
		return deskSignal{Kind: deskSignalTurn, Working: strings.EqualFold(status, "running")}
	case "approval":
		payload := decodeObject(f.Data)
		id, ok := payload["id"].(string)
		if !ok || strings.TrimSpace(id) == "" {
			return deskSignal{}
		}
		return deskSignal{Kind: deskSignalApprovalPending, ApprovalID: id}
	case "approval_resolved":
		payload := decodeObject(f.Data)
		id, ok := payload["id"].(string)
		if !ok || strings.TrimSpace(id) == "" {
			return deskSignal{}
		}
		return deskSignal{Kind: deskSignalApprovalResolved, ApprovalID: id}
	case "trust":
		payload := decodeObject(f.Data)
		trust, ok := payload["trust"].(map[string]any)
		if !ok {
			return deskSignal{}
		}
		enabled, ok := trust["enabled"].(bool)
		if !ok {
			return deskSignal{}
		}
		return deskSignal{Kind: deskSignalTrust, TrustEnabled: enabled}
	}
	return deskSignal{}
}

func decodeObject(data string) map[string]any {
	var payload map[string]any
	if err := json.Unmarshal([]byte(data), &payload); err != nil {
		return nil
	}
	return payload
}

// classifyBootID reads the server process boot id carried by the desk
// stream's snapshot frame. Other frames and payloads without a usable id report
// false, so a reconnect that cannot tell anything never reloads the panel.
func classifyBootID(f sseFrame) (string, bool) {
	if !strings.EqualFold(strings.TrimSpace(f.Event), "snapshot") {
		return "", false
	}
	payload := decodeObject(f.Data)
	boot, ok := payload["bootId"].(string)
	boot = strings.TrimSpace(boot)
	if !ok || boot == "" || len(boot) > panelBootMaxLen {
		return "", false
	}
	return boot, true
}

// parseApprovalIDs reads GET /api/v1/desk/approvals: {"approvals":[{"id":...}]}.
func parseApprovalIDs(body []byte) ([]string, error) {
	var payload struct {
		Approvals []struct {
			ID string `json:"id"`
		} `json:"approvals"`
	}
	if err := json.Unmarshal(body, &payload); err != nil {
		return nil, err
	}
	ids := make([]string, 0, len(payload.Approvals))
	for _, approval := range payload.Approvals {
		if strings.TrimSpace(approval.ID) != "" {
			ids = append(ids, approval.ID)
		}
	}
	return ids, nil
}

// parseTrustEnabled reads GET /api/v1/desk/trust: {"trust":{"enabled":bool}}.
func parseTrustEnabled(body []byte) (bool, error) {
	var payload struct {
		Trust struct {
			Enabled bool `json:"enabled"`
		} `json:"trust"`
	}
	if err := json.Unmarshal(body, &payload); err != nil {
		return false, err
	}
	return payload.Trust.Enabled, nil
}

// deskSignalClient reads the two small desk endpoints. The bearer token is
// resolved per request and never stored or logged.
type deskSignalClient struct {
	baseURL string
	token   func() string
	client  *http.Client
}

func newDeskSignalClient(baseURL string, token func() string) *deskSignalClient {
	return &deskSignalClient{
		baseURL: baseURL,
		token:   token,
		client:  &http.Client{Timeout: 5 * time.Second},
	}
}

func (c *deskSignalClient) pendingApprovalIDs(ctx context.Context) ([]string, error) {
	body, err := c.get(ctx, deskApprovalsPath)
	if err != nil {
		return nil, err
	}
	return parseApprovalIDs(body)
}

func (c *deskSignalClient) trustEnabled(ctx context.Context) (bool, error) {
	body, err := c.get(ctx, deskTrustPath)
	if err != nil {
		return false, err
	}
	return parseTrustEnabled(body)
}

func (c *deskSignalClient) get(ctx context.Context, path string) ([]byte, error) {
	req, err := http.NewRequestWithContext(ctx, http.MethodGet, c.baseURL+path, nil)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Accept", "application/json")
	if c.token != nil {
		if token := c.token(); token != "" {
			req.Header.Set("Authorization", "Bearer "+token)
		}
	}
	client := c.client
	if client == nil {
		client = &http.Client{Timeout: 5 * time.Second}
	}
	resp, err := client.Do(req)
	if err != nil {
		return nil, err
	}
	defer resp.Body.Close()
	if resp.StatusCode != http.StatusOK {
		// Drain a bounded amount so the connection can be reused, but never
		// surface the body: it can name projects or commands.
		_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4*1024))
		return nil, fmt.Errorf("desk signals: HTTP %d", resp.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, deskSignalMaxBody))
	if err != nil {
		return nil, err
	}
	if len(body) >= deskSignalMaxBody {
		return nil, errors.New("desk signals: respuesta demasiado grande")
	}
	return body, nil
}
