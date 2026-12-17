package main

import (
	"flag"
	"fmt"
	"io"
	"net/url"
	"os"
	"path/filepath"
	"strconv"
	"strings"
)

// Config is what the shell needs to reach the IDUPI server. Everything is
// resolved once at startup; the token is also re-read from disk on demand so a
// server regeneration does not leave the shell with a stale value.
type Config struct {
	// Port is the TCP port the server listens on (default 8788).
	Port int
	// BaseURL is the origin of the server, e.g. http://127.0.0.1:8788.
	BaseURL string
	// DeskURL is BaseURL + /desk unless the owner overrides it with -url.
	DeskURL string
	// Hotkey is the registration spec, e.g. "ctrl+alt+space".
	Hotkey string
	// StopHotkey is the panic stop for computer control, e.g. "ctrl+alt+esc".
	StopHotkey string
	// Backdrop is the DWM system backdrop material on Windows 11 22H2+:
	// Mica (default) or acrylic.
	Backdrop panelBackdrop
	// Token is the bearer token resolved at startup. It may be empty when no
	// token file exists yet; the shell shows a hint and still starts.
	Token string
	// TokenFile is the file the token was read from; empty when the token came
	// from a flag or the environment.
	TokenFile string
	// DataDir holds the persisted window state, the webview profile and logs.
	DataDir string
}

// configInput is the injectable environment of parseConfig. Tests supply their
// own args, environment and filesystem view.
type configInput struct {
	args     []string
	getenv   func(string) string
	exeDir   string
	cwd      string
	readFile func(string) ([]byte, error)
	stat     func(string) error
}

const (
	defaultPort       = 8788
	defaultHotkey     = "ctrl+alt+space"
	defaultStopHotkey = "ctrl+alt+esc"
	tokenFile         = ".idupi-token"
	appDirName        = "IDUPI"
)

// parseConfig resolves flags over environment over defaults, then finds the
// bearer token. It never logs or returns the token in errors.
func parseConfig(in configInput) (Config, error) {
	cfg := Config{
		Port:       defaultPort,
		Hotkey:     defaultHotkey,
		StopHotkey: defaultStopHotkey,
		Backdrop:   panelBackdropMica,
	}

	if raw := strings.TrimSpace(in.getenv("IDUPI_PORT")); raw != "" {
		n, err := strconv.Atoi(raw)
		if err != nil || n < 1 || n > 65535 {
			return Config{}, fmt.Errorf("IDUPI_PORT inválido: %q", raw)
		}
		cfg.Port = n
	}
	cfg.BaseURL = fmt.Sprintf("http://127.0.0.1:%d", cfg.Port)
	cfg.DeskURL = cfg.BaseURL + "/desk"
	urlOverride := strings.TrimSpace(in.getenv("IDUPI_DESK_URL"))
	token := strings.TrimSpace(in.getenv("IDUPI_TOKEN"))
	tokenFileFlag := strings.TrimSpace(in.getenv("IDUPI_TOKEN_FILE"))
	hotkey := strings.TrimSpace(in.getenv("IDUPI_DESK_HOTKEY"))
	if hotkey != "" {
		cfg.Hotkey = hotkey
	}
	stopHotkey := strings.TrimSpace(in.getenv("IDUPI_DESK_STOP_HOTKEY"))
	if stopHotkey != "" {
		cfg.StopHotkey = stopHotkey
	}
	backdrop := strings.TrimSpace(in.getenv("IDUPI_DESK_BACKDROP"))

	fs := flag.NewFlagSet("idupi-desk", flag.ContinueOnError)
	fs.SetOutput(io.Discard)
	port := fs.Int("port", cfg.Port, "puerto del servidor IDUPI")
	urlFlag := fs.String("url", urlOverride, "URL base del panel (por defecto http://127.0.0.1:<port>)")
	tokenFlag := fs.String("token", token, "token de acceso (por defecto se lee de .idupi-token)")
	tokenFile := fs.String("token-file", tokenFileFlag, "ruta del archivo con el token")
	hotkeyFlag := fs.String("hotkey", cfg.Hotkey, "atajo global (por defecto ctrl+alt+space)")
	stopHotkeyFlag := fs.String("stop-hotkey", cfg.StopHotkey, "atajo global para detener el control de la PC (por defecto ctrl+alt+esc)")
	backdropFlag := fs.String("backdrop", backdrop, "fondo del panel: mica (por defecto) o acrylic")
	if err := fs.Parse(in.args); err != nil {
		return Config{}, err
	}
	if fs.NArg() > 0 {
		return Config{}, fmt.Errorf("argumento no reconocido: %q", fs.Arg(0))
	}
	if *port < 1 || *port > 65535 {
		return Config{}, fmt.Errorf("puerto fuera de rango: %d", *port)
	}
	cfg.Port = *port
	cfg.Hotkey = strings.TrimSpace(*hotkeyFlag)
	cfg.StopHotkey = strings.TrimSpace(*stopHotkeyFlag)
	pref, err := parseBackdropPreference(*backdropFlag)
	if err != nil {
		return Config{}, err
	}
	cfg.Backdrop = pref

	// Base URL: an explicit override wins, otherwise derive from the port.
	base := strings.TrimSpace(*urlFlag)
	if base == "" {
		base = fmt.Sprintf("http://127.0.0.1:%d", cfg.Port)
	}
	base = strings.TrimRight(base, "/")
	baseURL, err := url.Parse(base)
	if err != nil || baseURL.Scheme == "" || baseURL.Host == "" {
		return Config{}, fmt.Errorf("URL inválida: %q", base)
	}
	if baseURL.Scheme != "http" && baseURL.Scheme != "https" {
		return Config{}, fmt.Errorf("URL no soportada (usa http o https): %q", base)
	}
	cfg.BaseURL = base
	if strings.HasSuffix(base, "/desk") {
		cfg.DeskURL = base
	} else {
		cfg.DeskURL = base + "/desk"
	}

	// Token precedence: explicit flag, environment, explicit file, discovered
	// .idupi-token walking up from the executable and then the working dir.
	explicitToken := strings.TrimSpace(*tokenFlag)
	explicitFile := strings.TrimSpace(*tokenFile)
	if explicitToken != "" {
		cfg.Token = explicitToken
	} else {
		path := ""
		if explicitFile != "" {
			path = explicitFile
		} else {
			path = discoverTokenFile(in)
		}
		if path != "" {
			cfg.TokenFile = path
			if data, err := in.readFile(path); err == nil {
				cfg.Token = strings.TrimSpace(string(data))
			}
		}
	}

	cfg.DataDir = filepath.Join(userConfigDirOrDefault(in), appDirName)
	return cfg, nil
}

// parseBackdropPreference accepts the -backdrop / IDUPI_DESK_BACKDROP values.
// Empty means the default (Mica); acrylic is the opt-in alternative that keeps
// the older blur material.
func parseBackdropPreference(raw string) (panelBackdrop, error) {
	switch strings.ToLower(strings.TrimSpace(raw)) {
	case "", "mica":
		return panelBackdropMica, nil
	case "acrylic", "transient":
		return panelBackdropAcrylic, nil
	default:
		return panelBackdropMica, fmt.Errorf("IDUPI_DESK_BACKDROP inválido: %q", raw)
	}
}

// userConfigDirOrDefault keeps parseConfig pure: it uses the injected
// environment when available and falls back to the OS config directory.
func userConfigDirOrDefault(in configInput) string {
	if in.getenv != nil {
		if v := strings.TrimSpace(in.getenv("APPDATA")); v != "" {
			return v
		}
	}
	if dir, err := os.UserConfigDir(); err == nil {
		return dir
	}
	return "."
}

// discoverTokenFile walks up from the executable directory and the working
// directory looking for .idupi-token. The built binary lives in
// idupi-server/desk-shell, so two levels up is the repository root.
func discoverTokenFile(in configInput) string {
	for _, start := range []string{in.exeDir, in.cwd} {
		if start == "" {
			continue
		}
		dir, err := filepath.Abs(start)
		if err != nil {
			continue
		}
		for depth := 0; depth < 6; depth++ {
			candidate := filepath.Join(dir, tokenFile)
			if in.stat != nil && in.stat(candidate) == nil {
				return candidate
			}
			parent := filepath.Dir(dir)
			if parent == dir {
				break
			}
			dir = parent
		}
	}
	return ""
}

// resolveToken returns the current token, re-reading the file when the token
// came from disk (the server can regenerate it between runs).
func (c Config) resolveToken(readFile func(string) ([]byte, error)) string {
	if c.TokenFile == "" {
		return c.Token
	}
	if data, err := readFile(c.TokenFile); err == nil {
		if token := strings.TrimSpace(string(data)); token != "" {
			return token
		}
	}
	return c.Token
}

// deskNavigationURL is what the WebView2 panel loads. The token travels in the
// URL fragment, matching the existing /terminal page: fragments never reach
// the server or a proxy log, and the page reads it with location.hash.
func deskNavigationURL(deskURL, token string) string {
	if token == "" {
		return deskURL
	}
	return deskURL + "#token=" + url.QueryEscape(token)
}

// deskNavigationURLForTurn adds the finished turn id to the same fragment the
// token already uses. It stays in the fragment so neither the server nor a
// proxy log ever sees the token or the turn id.
func deskNavigationURLForTurn(deskURL, token, turnID string) string {
	base := deskNavigationURL(deskURL, token)
	if base == "" || strings.TrimSpace(turnID) == "" {
		return base
	}
	separator := "#"
	if strings.Contains(base, "#") {
		separator = "&"
	}
	return base + separator + "turn=" + url.QueryEscape(strings.TrimSpace(turnID))
}

// redactURL removes the fragment and any userinfo so a URL is safe to log.
func redactURL(raw string) string {
	u, err := url.Parse(raw)
	if err != nil {
		return "<url inválida>"
	}
	u.Fragment = ""
	u.User = nil
	return u.String()
}
