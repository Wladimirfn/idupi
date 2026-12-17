package main

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"net/http"
	"strings"
	"time"
)

// Panic stop for computer control (G5a): the tray item, the global hotkey and
// the panel's Detener button all end in this POST. It deliberately carries no
// turn header: the server stops the live turn's session, whoever asks.

const computerStopPath = "/api/v1/desk/computer/stop"

// newComputerStopRequest is pure so a test can pin method, path and header.
func newComputerStopRequest(ctx context.Context, baseURL, token string) (*http.Request, error) {
	req, err := http.NewRequestWithContext(
		ctx,
		http.MethodPost,
		strings.TrimRight(baseURL, "/")+computerStopPath,
		bytes.NewBufferString("{}"),
	)
	if err != nil {
		return nil, err
	}
	req.Header.Set("Content-Type", "application/json")
	if token != "" {
		req.Header.Set("Authorization", "Bearer "+token)
	}
	return req, nil
}

// postComputerStop asks the server to stop the current computer session. The
// body is drained and never logged (it only carries `{ok, stopped}`).
func postComputerStop(ctx context.Context, client *http.Client, baseURL, token string) error {
	req, err := newComputerStopRequest(ctx, baseURL, token)
	if err != nil {
		return err
	}
	resp, err := client.Do(req)
	if err != nil {
		return err
	}
	defer resp.Body.Close()
	_, _ = io.Copy(io.Discard, io.LimitReader(resp.Body, 4096))
	if resp.StatusCode != http.StatusOK {
		return fmt.Errorf("computer stop: HTTP %d", resp.StatusCode)
	}
	return nil
}

// stopComputerControl runs in the background so the hotkey window never blocks
// its message loop on a dead server. Speech stops at once, before the server
// round trip, so panic stop cuts the voice even when the server is unreachable.
func (a *app) stopComputerControl() {
	if a.panel != nil {
		a.panel.stopSpeech()
	}
	// Panic stop also owns the microphone: no recognition outlives it.
	a.stopDictation()
	go func() {
		ctx, cancel := context.WithTimeout(a.ctx, 5*time.Second)
		defer cancel()
		client := &http.Client{Timeout: 5 * time.Second}
		if err := postComputerStop(ctx, client, a.cfg.BaseURL, a.token()); err != nil {
			a.logf("control: no se pudo detener (%v)", errKind(err))
			return
		}
		a.setControlling(false)
		a.logf("control: detenido por el dueño")
	}()
}
