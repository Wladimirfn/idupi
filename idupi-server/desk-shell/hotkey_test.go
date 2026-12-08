package main

import "testing"

func TestParseHotkeyValid(t *testing.T) {
	cases := []struct {
		spec string
		mods uint32
		vk   uint32
	}{
		{"ctrl+alt+space", modControl | modAlt, 0x20},
		{"ctrl+alt+esc", modControl | modAlt, 0x1B},
		{"Ctrl + Alt + Space", modControl | modAlt, 0x20},
		{"ctrl+shift+f12", modControl | modShift, 0x70 + 11},
		{"win+a", modWin, 0x41},
		{"meta+9", modWin, 0x39},
		{"alt+esc", modAlt, 0x1B},
		{"control+alt+return", modControl | modAlt, 0x0D},
		{"shift+f1", modShift, 0x70},
	}
	for _, tc := range cases {
		got, err := parseHotkey(tc.spec)
		if err != nil {
			t.Errorf("%q: unexpected error %v", tc.spec, err)
			continue
		}
		if got.Mods != tc.mods || got.VK != tc.vk {
			t.Errorf("%q = mods 0x%X vk 0x%X, want 0x%X 0x%X", tc.spec, got.Mods, got.VK, tc.mods, tc.vk)
		}
	}
}

func TestParseHotkeyInvalid(t *testing.T) {
	bad := []string{
		"",
		"ctrl",
		"ctrl+alt",
		"space",
		"ctrl+alt+notakey",
		"ctrl+alt+a+b",
		"ctrl+ctrl+a",
		"ctrl++a",
		"alt+f25",
		"ctrl+alt+",
	}
	for _, spec := range bad {
		if _, err := parseHotkey(spec); err == nil {
			t.Errorf("%q: expected an error", spec)
		}
	}
}
