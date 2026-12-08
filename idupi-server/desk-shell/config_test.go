package main

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func testEnv(values map[string]string) func(string) string {
	return func(key string) string { return values[key] }
}

func baseInput(t *testing.T, args ...string) configInput {
	t.Helper()
	dir := t.TempDir()
	return configInput{
		args:   args,
		getenv: testEnv(map[string]string{"APPDATA": dir}),
		exeDir: filepath.Join(dir, "repo", "idupi-server", "desk-shell"),
		cwd:    filepath.Join(dir, "repo"),
		readFile: func(string) ([]byte, error) {
			return nil, os.ErrNotExist
		},
		stat: func(string) error { return os.ErrNotExist },
	}
}

func TestConfigDefaults(t *testing.T) {
	cfg, err := parseConfig(baseInput(t))
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Port != 8788 {
		t.Errorf("Port = %d, want 8788", cfg.Port)
	}
	if cfg.BaseURL != "http://127.0.0.1:8788" {
		t.Errorf("BaseURL = %q", cfg.BaseURL)
	}
	if cfg.DeskURL != "http://127.0.0.1:8788/desk" {
		t.Errorf("DeskURL = %q", cfg.DeskURL)
	}
	if cfg.Hotkey != "ctrl+alt+space" {
		t.Errorf("Hotkey = %q", cfg.Hotkey)
	}
	if cfg.Token != "" || cfg.TokenFile != "" {
		t.Errorf("token should be empty, got %q from %q", cfg.Token, cfg.TokenFile)
	}
	if !strings.HasSuffix(cfg.DataDir, "IDUPI") {
		t.Errorf("DataDir = %q, want it under IDUPI", cfg.DataDir)
	}
}

func TestConfigEnvOverrides(t *testing.T) {
	in := baseInput(t)
	in.getenv = testEnv(map[string]string{
		"APPDATA":           filepath.Join(t.TempDir(), "appdata"),
		"IDUPI_PORT":        "9001",
		"IDUPI_TOKEN":       "env-token",
		"IDUPI_DESK_HOTKEY": "ctrl+shift+f9",
	})
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Port != 9001 || cfg.BaseURL != "http://127.0.0.1:9001" {
		t.Errorf("port/base = %d %q", cfg.Port, cfg.BaseURL)
	}
	if cfg.Token != "env-token" {
		t.Errorf("Token = %q", cfg.Token)
	}
	if cfg.Hotkey != "ctrl+shift+f9" {
		t.Errorf("Hotkey = %q", cfg.Hotkey)
	}
}

func TestConfigFlagsWinOverEnv(t *testing.T) {
	in := baseInput(t, "-port", "9100", "-token", "flag-token", "-hotkey", "alt+space")
	in.getenv = testEnv(map[string]string{"APPDATA": t.TempDir(), "IDUPI_PORT": "9001", "IDUPI_TOKEN": "env-token"})
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Port != 9100 || cfg.Token != "flag-token" || cfg.Hotkey != "alt+space" {
		t.Errorf("flags did not win: %+v", cfg)
	}
}

func TestConfigInvalidPort(t *testing.T) {
	in := baseInput(t, "-port", "70000")
	if _, err := parseConfig(in); err == nil {
		t.Fatal("expected an error for an out-of-range port")
	}
	in = baseInput(t)
	in.getenv = testEnv(map[string]string{"APPDATA": t.TempDir(), "IDUPI_PORT": "abc"})
	if _, err := parseConfig(in); err == nil {
		t.Fatal("expected an error for a non-numeric IDUPI_PORT")
	}
}

func TestConfigTokenFileDiscovery(t *testing.T) {
	in := baseInput(t)
	repo := filepath.Join(in.cwd)
	tokenPath := filepath.Join(repo, tokenFile)
	in.stat = func(path string) error {
		if path == tokenPath {
			return nil
		}
		return os.ErrNotExist
	}
	in.readFile = func(path string) ([]byte, error) {
		if path == tokenPath {
			return []byte("  file-token\n"), nil
		}
		return nil, os.ErrNotExist
	}
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Token != "file-token" {
		t.Errorf("Token = %q, want file-token", cfg.Token)
	}
	if cfg.TokenFile != tokenPath {
		t.Errorf("TokenFile = %q, want %q", cfg.TokenFile, tokenPath)
	}
}

func TestConfigExplicitTokenFileWinsOverDiscovery(t *testing.T) {
	in := baseInput(t, "-token-file", "C:/custom/token")
	in.stat = func(string) error { return nil }
	in.readFile = func(path string) ([]byte, error) {
		if path == "C:/custom/token" {
			return []byte("explicit"), nil
		}
		return []byte("discovered"), nil
	}
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Token != "explicit" || cfg.TokenFile != "C:/custom/token" {
		t.Errorf("explicit token file did not win: %+v", cfg)
	}
}

func TestConfigURLOverride(t *testing.T) {
	cfg, err := parseConfig(baseInput(t, "-url", "http://127.0.0.1:9999"))
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.DeskURL != "http://127.0.0.1:9999/desk" {
		t.Errorf("DeskURL = %q", cfg.DeskURL)
	}
	cfg, err = parseConfig(baseInput(t, "-url", "http://127.0.0.1:9999/desk"))
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.DeskURL != "http://127.0.0.1:9999/desk" {
		t.Errorf("DeskURL = %q", cfg.DeskURL)
	}
	if _, err := parseConfig(baseInput(t, "-url", "ftp://nope")); err == nil {
		t.Fatal("expected an error for a non-http URL")
	}
}

func TestConfigBackdropDefaultAndSwitch(t *testing.T) {
	cfg, err := parseConfig(baseInput(t))
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Backdrop != panelBackdropMica {
		t.Errorf("Backdrop = %v, want mica", cfg.Backdrop)
	}

	in := baseInput(t)
	in.getenv = testEnv(map[string]string{
		"APPDATA":             t.TempDir(),
		"IDUPI_DESK_BACKDROP": "acrylic",
	})
	envCfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig env: %v", err)
	}
	if envCfg.Backdrop != panelBackdropAcrylic {
		t.Errorf("env Backdrop = %v, want acrylic", envCfg.Backdrop)
	}

	flagCfg, err := parseConfig(baseInput(t, "-backdrop", "mica"))
	if err != nil {
		t.Fatalf("parseConfig flag: %v", err)
	}
	if flagCfg.Backdrop != panelBackdropMica {
		t.Errorf("flag Backdrop = %v, want mica", flagCfg.Backdrop)
	}

	if _, err := parseConfig(baseInput(t, "-backdrop", "glass")); err == nil {
		t.Fatal("expected an error for an unknown backdrop material")
	}
}

func TestConfigBackdropFlagWinsOverEnv(t *testing.T) {
	in := baseInput(t, "-backdrop", "acrylic")
	in.getenv = testEnv(map[string]string{
		"APPDATA":             t.TempDir(),
		"IDUPI_DESK_BACKDROP": "mica",
	})
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.Backdrop != panelBackdropAcrylic {
		t.Errorf("Backdrop = %v, want the acrylic flag", cfg.Backdrop)
	}
}

func TestParseBackdropPreference(t *testing.T) {
	tests := []struct {
		raw  string
		want panelBackdrop
	}{
		{"", panelBackdropMica},
		{"  MICA ", panelBackdropMica},
		{"Acrylic", panelBackdropAcrylic},
		{"transient", panelBackdropAcrylic},
	}
	for _, tt := range tests {
		got, err := parseBackdropPreference(tt.raw)
		if err != nil {
			t.Errorf("parseBackdropPreference(%q) error: %v", tt.raw, err)
			continue
		}
		if got != tt.want {
			t.Errorf("parseBackdropPreference(%q) = %v, want %v", tt.raw, got, tt.want)
		}
	}
}

func TestResolveTokenRereadsFile(t *testing.T) {
	cfg := Config{Token: "stale", TokenFile: "token.txt"}
	got := cfg.resolveToken(func(string) ([]byte, error) { return []byte("fresh\n"), nil })
	if got != "fresh" {
		t.Errorf("resolveToken = %q, want fresh", got)
	}
	// A read failure falls back to the startup value.
	got = cfg.resolveToken(func(string) ([]byte, error) { return nil, os.ErrNotExist })
	if got != "stale" {
		t.Errorf("resolveToken fallback = %q, want stale", got)
	}
	// No file means the token is returned as-is.
	if got := (Config{Token: "direct"}).resolveToken(nil); got != "direct" {
		t.Errorf("resolveToken direct = %q", got)
	}
}

func TestDeskNavigationURLHidesTokenInFragment(t *testing.T) {
	got := deskNavigationURL("http://127.0.0.1:8788/desk", "a b&c")
	want := "http://127.0.0.1:8788/desk#token=a+b%26c"
	if got != want {
		t.Errorf("deskNavigationURL = %q, want %q", got, want)
	}
	if got := deskNavigationURL("http://x/desk", ""); got != "http://x/desk" {
		t.Errorf("empty token URL = %q", got)
	}
}

func TestRedactURLDropsSecretParts(t *testing.T) {
	got := redactURL("http://user:pass@127.0.0.1:8788/desk#token=secret")
	if strings.Contains(got, "secret") || strings.Contains(got, "pass") {
		t.Errorf("redactURL leaked: %q", got)
	}
	if got != "http://127.0.0.1:8788/desk" {
		t.Errorf("redactURL = %q", got)
	}
}

func TestConfigStopHotkeyDefault(t *testing.T) {
	cfg, err := parseConfig(baseInput(t))
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.StopHotkey != "ctrl+alt+esc" {
		t.Errorf("StopHotkey = %q, want ctrl+alt+esc", cfg.StopHotkey)
	}
}

func TestConfigStopHotkeyOverrides(t *testing.T) {
	in := baseInput(t)
	in.getenv = testEnv(map[string]string{
		"APPDATA":                t.TempDir(),
		"IDUPI_DESK_STOP_HOTKEY": "ctrl+shift+f10",
	})
	cfg, err := parseConfig(in)
	if err != nil {
		t.Fatalf("parseConfig: %v", err)
	}
	if cfg.StopHotkey != "ctrl+shift+f10" {
		t.Errorf("env StopHotkey = %q", cfg.StopHotkey)
	}

	flagCfg, err := parseConfig(baseInput(t, "-stop-hotkey", "alt+f9"))
	if err != nil {
		t.Fatalf("parseConfig flag: %v", err)
	}
	if flagCfg.StopHotkey != "alt+f9" {
		t.Errorf("flag StopHotkey = %q", flagCfg.StopHotkey)
	}
}
