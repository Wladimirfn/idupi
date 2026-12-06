package main

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"strings"
	"testing"
)

func TestClassifyDeskSignal(t *testing.T) {
	cases := []struct {
		name  string
		frame sseFrame
		want  deskSignal
	}{
		{
			name:  "turn running",
			frame: sseFrame{Event: "turn", Data: `{"turn":{"id":"t1","status":"running"}}`},
			want:  deskSignal{Kind: deskSignalTurn, Working: true},
		},
		{
			name:  "turn finished",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"id":"t1","status":"done"}}`},
			want:  deskSignal{Kind: deskSignalTurn, Working: false},
		},
		{
			name:  "turn failed is not working",
			frame: sseFrame{Event: "turn_finished", Data: `{"turn":{"status":"failed"}}`},
			want:  deskSignal{Kind: deskSignalTurn, Working: false},
		},
		{
			name:  "approval pending",
			frame: sseFrame{Event: "approval", Data: `{"id":"dap-0123456789ab","title":"x","detail":"rm -rf"}`},
			want:  deskSignal{Kind: deskSignalApprovalPending, ApprovalID: "dap-0123456789ab"},
		},
		{
			name:  "approval resolved",
			frame: sseFrame{Event: "approval_resolved", Data: `{"id":"dap-0123456789ab","decision":"approved","source":"owner"}`},
			want:  deskSignal{Kind: deskSignalApprovalResolved, ApprovalID: "dap-0123456789ab"},
		},
		{
			name:  "trust on",
			frame: sseFrame{Event: "trust", Data: `{"trust":{"enabled":true,"forever":true}}`},
			want:  deskSignal{Kind: deskSignalTrust, TrustEnabled: true},
		},
		{
			name:  "trust off",
			frame: sseFrame{Event: "trust", Data: `{"trust":{"enabled":false}}`},
			want:  deskSignal{Kind: deskSignalTrust, TrustEnabled: false},
		},
		{
			name:  "case and spacing tolerated",
			frame: sseFrame{Event: " TRUST ", Data: `{"trust":{"enabled":true}}`},
			want:  deskSignal{Kind: deskSignalTrust, TrustEnabled: true},
		},
		{
			name:  "notification ignored",
			frame: sseFrame{Event: "notification", Data: `{"id":"n1"}`},
			want:  deskSignal{},
		},
		{
			name:  "malformed payload ignored",
			frame: sseFrame{Event: "approval", Data: `{`},
			want:  deskSignal{},
		},
		{
			name:  "approval without id ignored",
			frame: sseFrame{Event: "approval", Data: `{"kind":"run"}`},
			want:  deskSignal{},
		},
		{
			name:  "turn without status ignored",
			frame: sseFrame{Event: "turn", Data: `{"turn":{}}`},
			want:  deskSignal{},
		},
		{
			name:  "trust without enabled ignored",
			frame: sseFrame{Event: "trust", Data: `{"trust":{}}`},
			want:  deskSignal{},
		},
	}
	for _, tc := range cases {
		if got := classifyDeskSignal(tc.frame); got != tc.want {
			t.Errorf("%s: classify = %+v, want %+v", tc.name, got, tc.want)
		}
	}
}

func TestParseApprovalIDs(t *testing.T) {
	ids, err := parseApprovalIDs([]byte(`{"approvals":[{"id":"dap-1"},{"id":""},{"id":"dap-2"}]}`))
	if err != nil {
		t.Fatal(err)
	}
	if len(ids) != 2 || ids[0] != "dap-1" || ids[1] != "dap-2" {
		t.Fatalf("ids = %v", ids)
	}
	empty, err := parseApprovalIDs([]byte(`{"approvals":[]}`))
	if err != nil || len(empty) != 0 {
		t.Fatalf("empty = %v, err %v", empty, err)
	}
	if _, err := parseApprovalIDs([]byte(`nope`)); err == nil {
		t.Fatal("invalid JSON should fail")
	}
}

func TestParseTrustEnabled(t *testing.T) {
	on, err := parseTrustEnabled([]byte(`{"trust":{"enabled":true,"forever":true}}`))
	if err != nil || !on {
		t.Fatalf("trust = %v, err %v", on, err)
	}
	off, err := parseTrustEnabled([]byte(`{"trust":{"enabled":false}}`))
	if err != nil || off {
		t.Fatalf("trust = %v, err %v", off, err)
	}
	if _, err := parseTrustEnabled([]byte(`{`)); err == nil {
		t.Fatal("invalid JSON should fail")
	}
}

func TestDeskSignalClientReadsBothEndpoints(t *testing.T) {
	var auth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth = r.Header.Get("Authorization")
		switch r.URL.Path {
		case deskApprovalsPath:
			io.WriteString(w, `{"approvals":[{"id":"dap-0123456789ab"}]}`)
		case deskTrustPath:
			io.WriteString(w, `{"trust":{"enabled":true}}`)
		default:
			http.NotFound(w, r)
		}
	}))
	defer srv.Close()

	client := newDeskSignalClient(srv.URL, func() string { return "secret-token" })
	ids, err := client.pendingApprovalIDs(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if len(ids) != 1 || ids[0] != "dap-0123456789ab" {
		t.Errorf("ids = %v", ids)
	}
	trust, err := client.trustEnabled(context.Background())
	if err != nil || !trust {
		t.Errorf("trust = %v, err %v", trust, err)
	}
	if auth != "Bearer secret-token" {
		t.Errorf("authorization = %q", auth)
	}
}

func TestDeskSignalClientHTTPErrorDoesNotLeakBody(t *testing.T) {
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
		io.WriteString(w, `{"detail":"C:\\Users\\someone\\secreto.txt"}`)
	}))
	defer srv.Close()

	client := newDeskSignalClient(srv.URL, func() string { return "" })
	_, err := client.pendingApprovalIDs(context.Background())
	if err == nil {
		t.Fatal("expected an error")
	}
	if strings.Contains(err.Error(), "secreto") || strings.Contains(err.Error(), "someone") {
		t.Fatalf("error leaked the body: %v", err)
	}
	if !strings.Contains(err.Error(), "500") || !strings.Contains(err.Error(), "desk signals:") {
		t.Errorf("error should carry the status: %v", err)
	}
}


func TestClassifyBootID(t *testing.T) {
	cases := []struct {
		name  string
		frame sseFrame
		boot  string
		ok    bool
	}{
		{"snapshot boot", sseFrame{Event: "snapshot", Data: `{"bootId":"boot-1","trust":{}}`}, "boot-1", true},
		{"snapshot boot trimmed", sseFrame{Event: "snapshot", Data: `{"bootId":"  boot-2  "}`}, "boot-2", true},
		{"snapshot without boot", sseFrame{Event: "snapshot", Data: `{"trust":{}}`}, "", false},
		{"snapshot empty boot", sseFrame{Event: "snapshot", Data: `{"bootId":""}`}, "", false},
		{"snapshot numeric boot", sseFrame{Event: "snapshot", Data: `{"bootId":5}`}, "", false},
		{"other event carries no boot", sseFrame{Event: "turn", Data: `{"bootId":"boot-1"}`}, "", false},
		{"snapshot malformed", sseFrame{Event: "snapshot", Data: `{`}, "", false},
	}
	for _, tc := range cases {
		t.Run(tc.name, func(t *testing.T) {
			boot, ok := classifyBootID(tc.frame)
			if boot != tc.boot || ok != tc.ok {
				t.Errorf("classifyBootID(%v) = (%q, %t), want (%q, %t)", tc.frame, boot, ok, tc.boot, tc.ok)
			}
		})
	}
}
