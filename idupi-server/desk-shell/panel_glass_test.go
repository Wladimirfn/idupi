package main

import (
	"strings"
	"testing"
)

func TestParsePanelMessage(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		want panelMessage
	}{
		{"hide", `{"type":"hide"}`, panelMessageHide},
		{"drag", `{"type":"drag"}`, panelMessageDrag},
		{"whitespace around json", "  { \"type\" : \"hide\" }\n", panelMessageHide},
		{"unknown type", `{"type":"minimize"}`, panelMessageNone},
		{"missing type", `{"action":"hide"}`, panelMessageNone},
		{"numeric type", `{"type":5}`, panelMessageNone},
		{"case sensitive", `{"type":"Hide"}`, panelMessageNone},
		{"not an object", `"hide"`, panelMessageNone},
		{"array", `["hide"]`, panelMessageNone},
		{"malformed", `{"type":`, panelMessageNone},
		{"empty", "", panelMessageNone},
		{"blank", "   ", panelMessageNone},
		{"oversized", `{"type":"hide","pad":"` + strings.Repeat("x", 600) + `"}`, panelMessageNone},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := parsePanelMessage(tt.raw); got != tt.want {
				t.Errorf("parsePanelMessage(%q) = %v, want %v", tt.raw, got, tt.want)
			}
		})
	}
}

func TestPlanPanelChrome(t *testing.T) {
	tests := []struct {
		build uint32
		want  panelChromePlan
	}{
		{0, panelChromePlan{Background: webviewBackgroundDark}},
		{17762, panelChromePlan{Background: webviewBackgroundDark}},
		{17763, panelChromePlan{Background: webviewBackgroundDark, DarkMode: true}},
		{19044, panelChromePlan{Background: webviewBackgroundDark, DarkMode: true}},
		{21999, panelChromePlan{Background: webviewBackgroundDark, DarkMode: true}},
		{22000, panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			ExtendFrame: true,
		}},
		{22620, panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			ExtendFrame: true,
		}},
		{22621, panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			Backdrop:    true,
			ExtendFrame: true,
		}},
		{26100, panelChromePlan{
			Background:  webviewBackgroundTransparent,
			DarkMode:    true,
			Rounded:     true,
			Backdrop:    true,
			ExtendFrame: true,
		}},
	}
	for _, tt := range tests {
		if got := planPanelChrome(tt.build); got != tt.want {
			t.Errorf("planPanelChrome(%d) = %+v, want %+v", tt.build, got, tt.want)
		}
	}
}

func TestPanelBackgroundColorsAreArgb(t *testing.T) {
	for _, color := range []string{webviewBackgroundTransparent, webviewBackgroundDark} {
		if len(color) != 8 {
			t.Errorf("background %q is not 8 hex digits", color)
		}
	}
	if !strings.HasPrefix(webviewBackgroundTransparent, "00") {
		t.Errorf("transparent background %q must have zero alpha", webviewBackgroundTransparent)
	}
	if !strings.HasPrefix(webviewBackgroundDark, "FF") {
		t.Errorf("dark fallback %q must be opaque", webviewBackgroundDark)
	}
}

func TestDarkModeAttribute(t *testing.T) {
	tests := []struct {
		build uint32
		want  uintptr
	}{
		{17763, dwmwaUseImmersiveDarkModeOld},
		{19040, dwmwaUseImmersiveDarkModeOld},
		{19041, dwmwaUseImmersiveDarkMode},
		{22621, dwmwaUseImmersiveDarkMode},
	}
	for _, tt := range tests {
		if got := darkModeAttribute(tt.build); got != tt.want {
			t.Errorf("darkModeAttribute(%d) = %d, want %d", tt.build, got, tt.want)
		}
	}
}

func TestFramelessPanelStyle(t *testing.T) {
	style := framelessPanelStyle()
	if style&wsPopup == 0 {
		t.Error("panel style is not a popup")
	}
	if style&wsThickFrame == 0 {
		t.Error("panel style lost the resize frame")
	}
	if style&wsCaption != 0 {
		t.Error("panel style still has a caption")
	}
	if style != wsPopup|wsThickFrame {
		t.Errorf("panel style = %#x, want only WS_POPUP|WS_THICKFRAME", style)
	}
}
