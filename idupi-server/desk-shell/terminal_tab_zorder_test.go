//go:build windows

package main

import "testing"

// The bookmark used to be a topmost tool window, so it stayed over every other
// application when the panel went behind one. It is now an owned window of the
// panel: no topmost bit, and every placement keeps the z-order the owner
// relationship decided.
func TestTerminalTabIsOwnedByThePanelInsteadOfTopmost(t *testing.T) {
	exStyle := terminalTabExStyle()
	if exStyle&wsExTopmost != 0 {
		t.Fatalf("terminalTabExStyle() must not include WS_EX_TOPMOST: %#x", exStyle)
	}
	for name, bit := range map[string]uintptr{
		"WS_EX_LAYERED":    wsExLayered,
		"WS_EX_TOOLWINDOW": wsExToolWindow,
		"WS_EX_NOACTIVATE": wsExNoActivate,
	} {
		if exStyle&bit == 0 {
			t.Fatalf("terminalTabExStyle() lost %s: %#x", name, exStyle)
		}
	}

	flags := terminalTabShowFlags()
	if flags&swpNoZOrder == 0 {
		t.Fatalf("terminalTabShowFlags() must keep SWP_NOZORDER: %#x", flags)
	}
	for name, bit := range map[string]uint32{
		"SWP_SHOWWINDOW": swpShowWindow,
		"SWP_NOACTIVATE": swpNoActivate,
	} {
		if flags&bit == 0 {
			t.Fatalf("terminalTabShowFlags() lost %s: %#x", name, flags)
		}
	}
	if gwlpOwner != -8 {
		t.Fatalf("gwlpOwner = %d, want GWLP_HWNDPARENT (-8)", gwlpOwner)
	}
}
