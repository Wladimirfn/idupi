package main

import (
	"context"
	"net"
	"net/url"
	"strings"
	"time"
)

// hostPort turns a base URL into the host:port a TCP dial needs.
func hostPort(baseURL string) string {
	u, err := url.Parse(baseURL)
	if err != nil || u.Host == "" {
		return ""
	}
	if u.Port() != "" {
		return u.Host
	}
	switch u.Scheme {
	case "https":
		return net.JoinHostPort(u.Hostname(), "443")
	default:
		return net.JoinHostPort(u.Hostname(), "80")
	}
}

// serverReachable is a cheap liveness probe: a TCP connect to the server port.
// It intentionally does not authenticate, so it works before any token exists
// and cannot leak the token to a wrong process. The worker treats a successful
// connect as "the server may be up"; the WebView2 navigation and the SSE stream
// are the authoritative failures.
func serverReachable(ctx context.Context, addr string, timeout time.Duration) bool {
	if strings.TrimSpace(addr) == "" {
		return false
	}
	dialer := net.Dialer{Timeout: timeout}
	conn, err := dialer.DialContext(ctx, "tcp", addr)
	if err != nil {
		return false
	}
	_ = conn.Close()
	return true
}
