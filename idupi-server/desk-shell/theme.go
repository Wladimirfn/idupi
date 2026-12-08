package main

import (
	"context"
	"encoding/json"
	"errors"
	"strings"
)

// Shared app settings: the theme accent the phone and the desk shell render
// with. GET /api/v1/app-settings carries the authority; the desk stream repeats
// it in `settings` events and in the `snapshot` frame's `settings` field.
//
// This file only maps the server's theme block to one ink and falls back to
// indigo on anything it cannot understand. The payload itself is never logged:
// log lines stay at the "theme updated" kind level.

const appSettingsPath = "/api/v1/app-settings"

// themeSettings is the subset of the shared settings the shell needs.
type themeSettings struct {
	Mode   string `json:"mode"`
	Preset string `json:"preset"`
	Custom struct {
		AccentArgb uint32 `json:"accentArgb"`
	} `json:"custom"`
}

// appSettingsPayload covers both shapes the shell receives: the GET body and
// the `settings` event carry `theme` at the top level, while a desk `snapshot`
// nests it under `settings`.
type appSettingsPayload struct {
	Revision int            `json:"revision"`
	Theme    *themeSettings `json:"theme"`
	Settings *struct {
		Revision int            `json:"revision"`
		Theme    *themeSettings `json:"theme"`
	} `json:"settings"`
}

// presetAccents mirrors ThemePalettes.presets in the phone app: the five
// curated accent values. CUSTOM mode uses its own accentArgb instead.
var presetAccents = map[string]rgba{
	"INDIGO":  rgb(0x6366F1),
	"COBALT":  rgb(0x2563EB),
	"EMERALD": rgb(0x10B981),
	"AMBER":   rgb(0xF59E0B),
	"CORAL":   rgb(0xF43F5E),
}

// accentFromARGB converts the server's unsigned ARGB value to opaque ink.
// Alpha is ignored: theme accents are always opaque.
func accentFromARGB(argb uint32) rgba {
	return rgba{
		r: float64((argb>>16)&0xFF) / 255,
		g: float64((argb>>8)&0xFF) / 255,
		b: float64(argb&0xFF) / 255,
		a: 1,
	}
}

// accentFromTheme resolves one theme block. A missing mode, preset or custom
// accent falls back to indigo: the shell must always have a usable ink.
func accentFromTheme(theme *themeSettings) rgba {
	if theme == nil {
		return colIndigo
	}
	switch strings.ToUpper(strings.TrimSpace(theme.Mode)) {
	case "CUSTOM":
		if theme.Custom.AccentArgb != 0 {
			return accentFromARGB(theme.Custom.AccentArgb)
		}
		return colIndigo
	case "DARK", "LIGHT":
		if accent, ok := presetAccents[strings.ToUpper(strings.TrimSpace(theme.Preset))]; ok {
			return accent
		}
		return colIndigo
	default:
		return colIndigo
	}
}

// parseAppSettingsAccent reads GET /api/v1/app-settings. A body without a theme
// is an error so the caller can fall back to indigo.
func parseAppSettingsAccent(body []byte) (rgba, error) {
	var payload appSettingsPayload
	if err := json.Unmarshal(body, &payload); err != nil {
		return colIndigo, errors.New("desk signals: ajustes ilegibles")
	}
	if payload.Theme == nil {
		return colIndigo, errors.New("desk signals: ajustes sin tema")
	}
	return accentFromTheme(payload.Theme), nil
}

// classifyThemeSettings maps a stream frame to the accent it announces. The
// second result is true only for frames that carry (or claim to carry) shared
// settings; malformed `settings` frames fall back to indigo, while unrelated
// frames are ignored.
func classifyThemeSettings(f sseFrame) (rgba, bool) {
	event := strings.ToLower(strings.TrimSpace(f.Event))
	if event != "settings" && event != "snapshot" {
		return rgba{}, false
	}
	var payload appSettingsPayload
	if err := json.Unmarshal([]byte(f.Data), &payload); err != nil {
		if event == "settings" {
			return colIndigo, true
		}
		return rgba{}, false
	}
	if event == "settings" {
		return accentFromTheme(payload.Theme), true
	}
	if payload.Settings == nil {
		return rgba{}, false
	}
	return accentFromTheme(payload.Settings.Theme), true
}

// appAccent fetches the shared theme with the same bearer token as the other
// desk clients. The token is resolved per request and never logged.
func (c *deskSignalClient) appAccent(ctx context.Context) (rgba, error) {
	body, err := c.get(ctx, appSettingsPath)
	if err != nil {
		return colIndigo, err
	}
	return parseAppSettingsAccent(body)
}
