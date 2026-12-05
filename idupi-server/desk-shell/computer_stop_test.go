package main

import (
	"context"
	"net/http"
	"net/http/httptest"
	"testing"
	"time"
)

func TestComputerStopRequestCarriesBearerToken(t *testing.T) {
	ctx := context.Background()
	req, err := newComputerStopRequest(ctx, "http://127.0.0.1:8788/", "secret-token")
	if err != nil {
		t.Fatalf("newComputerStopRequest: %v", err)
	}
	if req.Method != http.MethodPost {
		t.Errorf("method = %s", req.Method)
	}
	if got := req.URL.String(); got != "http://127.0.0.1:8788/api/v1/desk/computer/stop" {
		t.Errorf("url = %q", got)
	}
	if got := req.Header.Get("Authorization"); got != "Bearer secret-token" {
		t.Errorf("authorization = %q", got)
	}
	if got := req.Header.Get("Content-Type"); got != "application/json" {
		t.Errorf("content-type = %q", got)
	}
}

func TestComputerStopRequestWithoutTokenOmitsHeader(t *testing.T) {
	req, err := newComputerStopRequest(context.Background(), "http://127.0.0.1:8788", "")
	if err != nil {
		t.Fatalf("newComputerStopRequest: %v", err)
	}
	if got := req.Header.Get("Authorization"); got != "" {
		t.Errorf("authorization = %q, want empty", got)
	}
}

func TestPostComputerStop(t *testing.T) {
	var method, path, auth string
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		method = r.Method
		path = r.URL.Path
		auth = r.Header.Get("Authorization")
		w.Header().Set("Content-Type", "application/json")
		_, _ = w.Write([]byte(`{"ok":true,"stopped":true}`))
	}))
	defer server.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if err := postComputerStop(ctx, server.Client(), server.URL, "tok"); err != nil {
		t.Fatalf("postComputerStop: %v", err)
	}
	if method != http.MethodPost || path != computerStopPath {
		t.Errorf("request = %s %s", method, path)
	}
	if auth != "Bearer tok" {
		t.Errorf("authorization = %q", auth)
	}
}

func TestPostComputerStopFailsOnServerError(t *testing.T) {
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusServiceUnavailable)
	}))
	defer server.Close()

	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if err := postComputerStop(ctx, server.Client(), server.URL, "tok"); err == nil {
		t.Fatal("expected an error for HTTP 503")
	}
}
