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

func TestPanelRemovesNonClient(t *testing.T) {
	if panelRemovesNonClient(0) {
		t.Error("wParam FALSE must keep the default non-client calculation")
	}
	if !panelRemovesNonClient(1) {
		t.Error("wParam TRUE must drop the non-client area")
	}
}

func TestPanelResizeEdgeScalesWithDPI(t *testing.T) {
	tests := []struct {
		dpi  uint32
		want int32
	}{
		{96, 6},
		{120, 8},
		{144, 9},
		{192, 12},
	}
	for _, tt := range tests {
		if got := panelResizeEdge(tt.dpi); got != tt.want {
			t.Errorf("panelResizeEdge(%d) = %d, want %d", tt.dpi, got, tt.want)
		}
	}
}

func TestPanelHitTestZones(t *testing.T) {
	const width, height, edge = 400, 600, 6
	tests := []struct {
		name string
		x, y int32
		want uintptr
	}{
		{"top-left corner", 0, 0, htTopLeft},
		{"top edge", 200, 2, htTop},
		{"top-right corner", 399, 5, htTopRight},
		{"left edge", 2, 300, htLeft},
		{"right edge", 398, 300, htRight},
		{"bottom-left corner", 1, 599, htBottomLeft},
		{"bottom edge", 200, 595, htBottom},
		{"bottom-right corner", 399, 598, htBottomRight},
		{"just inside left", 6, 300, htClient},
		{"just inside top", 200, 6, htClient},
		{"center", 200, 300, htClient},
		{"just before right band", 393, 300, htClient},
		{"just before bottom band", 200, 593, htClient},
		{"outside client", -1, 300, htClient},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			if got := panelHitTest(tt.x, tt.y, width, height, edge); got != tt.want {
				t.Errorf("panelHitTest(%d, %d) = %d, want %d", tt.x, tt.y, got, tt.want)
			}
		})
	}
}

func TestPanelHitTestDegenerate(t *testing.T) {
	if got := panelHitTest(0, 0, 0, 0, 6); got != htClient {
		t.Errorf("zero-size panel = %d, want htClient", got)
	}
	if got := panelHitTest(0, 0, 400, 600, 0); got != htClient {
		t.Errorf("zero edge = %d, want htClient", got)
	}
}

func TestPanelInitScriptMarksGlassShell(t *testing.T) {
	script := panelInitScript("token")
	if !strings.Contains(script, "classList.add(\"in-shell\")") {
		t.Fatal("init script must add the in-shell class")
	}
	if !strings.Contains(script, "addEventListener(\"DOMContentLoaded\", markInShell)") {
		t.Fatal("init script must re-apply the in-shell class on DOMContentLoaded")
	}
	if strings.Index(script, "in-shell") > strings.Index(script, "__IDUPI_DESK_TOKEN__") {
		t.Fatal("in-shell must be applied before the token/fetch plumbing")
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
