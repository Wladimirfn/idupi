package main

import (
	"context"
	"io"
	"net/http"
	"net/http/httptest"
	"testing"
)

func TestPresetAccentsMirrorThePhoneTheme(t *testing.T) {
	cases := map[string]uint32{
		"INDIGO":  0x6366F1,
		"COBALT":  0x2563EB,
		"EMERALD": 0x10B981,
		"AMBER":   0xF59E0B,
		"CORAL":   0xF43F5E,
	}
	for preset, argb := range cases {
		theme := &themeSettings{Mode: "DARK", Preset: preset}
		if got, want := accentFromTheme(theme), accentFromARGB(argb); got != want {
			t.Errorf("%s accent = %+v, want %+v", preset, got, want)
		}
		// LIGHT uses the same preset accent.
		theme.Mode = "LIGHT"
		if got := accentFromTheme(theme); got != accentFromARGB(argb) {
			t.Errorf("%s light accent = %+v, want %+v", preset, got, accentFromARGB(argb))
		}
	}
}

func TestCustomAccentUsesTheCustomArgb(t *testing.T) {
	theme := &themeSettings{Mode: "CUSTOM", Preset: "CORAL"}
	theme.Custom.AccentArgb = 0xFF10B981
	want := accentFromARGB(0xFF10B981)
	if got := accentFromTheme(theme); got != want {
		t.Errorf("custom accent = %+v, want %+v", got, want)
	}
	// Alpha is ignored: the accent is always opaque.
	if got := accentFromARGB(0x0010B981); got != want {
		t.Errorf("transparent custom accent = %+v, want opaque %+v", got, want)
	}
	// CUSTOM without an accent falls back to indigo.
	empty := &themeSettings{Mode: "CUSTOM"}
	if got := accentFromTheme(empty); got != colIndigo {
		t.Errorf("empty custom accent = %+v, want indigo", got)
	}
}

func TestUnknownThemeFallsBackToIndigo(t *testing.T) {
	cases := []*themeSettings{
		nil,
		{Mode: "NEON", Preset: "COBALT"},
		{Mode: "DARK", Preset: "MAGENTA"},
		{},
	}
	for _, theme := range cases {
		if got := accentFromTheme(theme); got != colIndigo {
			t.Errorf("theme %+v accent = %+v, want indigo", theme, got)
		}
	}
}

func TestParseAppSettingsAccent(t *testing.T) {
	body := []byte(`{"revision":7,"theme":{"mode":"DARK","preset":"COBALT","custom":{"accentArgb":4294967295,"backgroundArgb":4278190080,"cardArgb":4278190080,"textArgb":4294967295}},"agent":{"agent":"claude"},"options":{"presets":["INDIGO"]}}`)
	got, err := parseAppSettingsAccent(body)
	if err != nil {
		t.Fatal(err)
	}
	if want := accentFromARGB(0xFF2563EB); got != want {
		t.Errorf("GET accent = %+v, want %+v", got, want)
	}
	if _, err := parseAppSettingsAccent([]byte(`{`)); err == nil {
		t.Error("malformed settings should fail")
	}
	if _, err := parseAppSettingsAccent([]byte(`{"revision":1}`)); err == nil {
		t.Error("settings without a theme should fail")
	}
}

func TestClassifyThemeSettingsEvents(t *testing.T) {
	coral := accentFromARGB(0xFFF43F5E)
	cases := []struct {
		name  string
		frame sseFrame
		want  rgba
		ok    bool
	}{
		{
			name:  "settings event",
			frame: sseFrame{Event: "settings", Data: `{"revision":3,"theme":{"mode":"DARK","preset":"CORAL"},"agent":{}}`},
			want:  coral,
			ok:    true,
		},
		{
			name:  "snapshot nests settings",
			frame: sseFrame{Event: "snapshot", Data: `{"settings":{"revision":3,"theme":{"mode":"LIGHT","preset":"CORAL"}},"computer":{"active":false}}`},
			want:  coral,
			ok:    true,
		},
		{
			name:  "snapshot without settings is ignored",
			frame: sseFrame{Event: "snapshot", Data: `{"computer":{"active":false}}`},
			ok:    false,
		},
		{
			name:  "malformed settings falls back",
			frame: sseFrame{Event: "settings", Data: `{`},
			want:  colIndigo,
			ok:    true,
		},
		{
			name:  "settings without theme falls back",
			frame: sseFrame{Event: "settings", Data: `{"revision":3}`},
			want:  colIndigo,
			ok:    true,
		},
		{
			name:  "unknown event ignored",
			frame: sseFrame{Event: "turn", Data: `{"theme":{"mode":"DARK","preset":"CORAL"}}`},
			ok:    false,
		},
	}
	for _, tc := range cases {
		got, ok := classifyThemeSettings(tc.frame)
		if ok != tc.ok {
			t.Errorf("%s: ok = %v, want %v", tc.name, ok, tc.ok)
			continue
		}
		if ok && got != tc.want {
			t.Errorf("%s: accent = %+v, want %+v", tc.name, got, tc.want)
		}
	}
}

func TestAppSettingsClientUsesTheBearerToken(t *testing.T) {
	var auth string
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		auth = r.Header.Get("Authorization")
		if r.URL.Path != appSettingsPath {
			http.NotFound(w, r)
			return
		}
		io.WriteString(w, `{"revision":2,"theme":{"mode":"CUSTOM","custom":{"accentArgb":4294967295}},"agent":{},"options":{}}`)
	}))
	defer srv.Close()

	client := newDeskSignalClient(srv.URL, func() string { return "secret-token" })
	accent, err := client.appAccent(context.Background())
	if err != nil {
		t.Fatal(err)
	}
	if want := accentFromARGB(0xFFFFFFFF); accent != want {
		t.Errorf("accent = %+v, want %+v", accent, want)
	}
	if auth != "Bearer secret-token" {
		t.Errorf("authorization = %q", auth)
	}

	failing := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		w.WriteHeader(http.StatusInternalServerError)
		io.WriteString(w, `{"detail":"secret"}`)
	}))
	defer failing.Close()
	if _, err := newDeskSignalClient(failing.URL, func() string { return "" }).appAccent(context.Background()); err == nil {
		t.Error("HTTP 500 should fail")
	}
}
