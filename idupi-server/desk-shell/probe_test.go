package main

import (
	"context"
	"net"
	"testing"
	"time"
)

func TestHostPort(t *testing.T) {
	cases := map[string]string{
		"http://127.0.0.1:8788":  "127.0.0.1:8788",
		"http://127.0.0.1":       "127.0.0.1:80",
		"https://example.test":   "example.test:443",
		"http://localhost:9000/": "localhost:9000",
	}
	for in, want := range cases {
		if got := hostPort(in); got != want {
			t.Errorf("hostPort(%q) = %q, want %q", in, got, want)
		}
	}
	if got := hostPort(""); got != "" {
		t.Errorf("hostPort(empty) = %q", got)
	}
}

func TestServerReachable(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	addr := ln.Addr().String()
	if !serverReachable(context.Background(), addr, time.Second) {
		t.Error("a listening port should be reachable")
	}
	ln.Close()
	if serverReachable(context.Background(), addr, 300*time.Millisecond) {
		t.Error("a closed port should not be reachable")
	}
	if serverReachable(context.Background(), "", time.Second) {
		t.Error("an empty address should not be reachable")
	}
}
