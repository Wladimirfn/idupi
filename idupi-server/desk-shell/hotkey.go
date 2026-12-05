package main

import (
	"fmt"
	"strings"
)

// Windows hotkey modifiers (RegisterHotKey). MOD_NOREPEAT is added at
// registration time, not by the parser.
const (
	modAlt     uint32 = 0x0001
	modControl uint32 = 0x0002
	modShift   uint32 = 0x0004
	modWin     uint32 = 0x0008
)

// hotkey is the parsed form of a spec such as "ctrl+alt+space".
type hotkey struct {
	Mods uint32
	VK   uint32
}

// namedKeys is the small set of keys the shell accepts by name. Letters and
// digits are handled separately; function keys are handled by prefix.
var namedKeys = map[string]uint32{
	"space":    0x20,
	"tab":      0x09,
	"enter":    0x0D,
	"return":   0x0D,
	"esc":      0x1B,
	"escape":   0x1B,
	"back":     0x08,
	"delete":   0x2E,
	"del":      0x2E,
	"insert":   0x2D,
	"home":     0x24,
	"end":      0x23,
	"pageup":   0x21,
	"pagedown": 0x22,
	"up":       0x26,
	"down":     0x28,
	"left":     0x25,
	"right":    0x27,
	"plus":     0xBB,
	"minus":    0xBD,
}

// parseHotkey accepts "ctrl+alt+space" style specs. It requires at least one
// modifier and exactly one key, and rejects unknown tokens instead of guessing
// a key the owner did not ask for.
func parseHotkey(spec string) (hotkey, error) {
	raw := strings.TrimSpace(strings.ToLower(spec))
	if raw == "" {
		return hotkey{}, fmt.Errorf("atajo vacío (ejemplo: ctrl+alt+space)")
	}
	parts := strings.Split(raw, "+")
	var hk hotkey
	keySet := false
	for _, part := range parts {
		token := strings.TrimSpace(part)
		if token == "" {
			return hotkey{}, fmt.Errorf("atajo inválido: %q", spec)
		}
		switch token {
		case "ctrl", "control":
			if hk.Mods&modControl != 0 {
				return hotkey{}, fmt.Errorf("modificador repetido en %q", spec)
			}
			hk.Mods |= modControl
			continue
		case "alt":
			if hk.Mods&modAlt != 0 {
				return hotkey{}, fmt.Errorf("modificador repetido en %q", spec)
			}
			hk.Mods |= modAlt
			continue
		case "shift":
			if hk.Mods&modShift != 0 {
				return hotkey{}, fmt.Errorf("modificador repetido en %q", spec)
			}
			hk.Mods |= modShift
			continue
		case "win", "meta", "super", "windows":
			if hk.Mods&modWin != 0 {
				return hotkey{}, fmt.Errorf("modificador repetido en %q", spec)
			}
			hk.Mods |= modWin
			continue
		}
		if keySet {
			return hotkey{}, fmt.Errorf("solo se admite una tecla en %q", spec)
		}
		vk, err := keyCode(token)
		if err != nil {
			return hotkey{}, fmt.Errorf("%v en %q", err, spec)
		}
		hk.VK = vk
		keySet = true
	}
	if hk.Mods == 0 {
		return hotkey{}, fmt.Errorf("el atajo %q necesita al menos un modificador", spec)
	}
	if !keySet {
		return hotkey{}, fmt.Errorf("el atajo %q no tiene tecla", spec)
	}
	return hk, nil
}

func keyCode(token string) (uint32, error) {
	if len(token) == 1 {
		c := token[0]
		switch {
		case c >= 'a' && c <= 'z':
			return uint32(c - 'a' + 'A'), nil
		case c >= '0' && c <= '9':
			return uint32(c), nil
		}
	}
	if vk, ok := namedKeys[token]; ok {
		return vk, nil
	}
	if strings.HasPrefix(token, "f") && len(token) <= 3 {
		var n int
		if _, err := fmt.Sscanf(token, "f%d", &n); err == nil && n >= 1 && n <= 24 {
			return uint32(0x70 + n - 1), nil
		}
	}
	return 0, fmt.Errorf("tecla desconocida %q", token)
}
