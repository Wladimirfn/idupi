package main

import (
	"reflect"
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
		{"show", `{"type":"show"}`, panelMessageShow},
		{"drag", `{"type":"drag"}`, panelMessageDrag},
		{"maximize", `{"type":"maximize"}`, panelMessageMaximize},
		{"capture begin", `{"type":"capture_begin"}`, panelMessageCaptureBegin},
		{"capture end", `{"type":"capture_end"}`, panelMessageCaptureEnd},
		{"drawer open is ignored", `{"type":"drawer","open":true}`, panelMessageNone},
		{"drawer closed is ignored", `{"type":"drawer","open":false}`, panelMessageNone},
		{"whitespace around json", "  { \"type\" : \"hide\" }\n", panelMessageHide},
		{"drawer missing open", `{"type":"drawer"}`, panelMessageNone},
		{"drawer non-boolean open", `{"type":"drawer","open":"false"}`, panelMessageNone},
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

func TestParseCaptureOverlayPath(t *testing.T) {
	path := `C:\Users\elmas\data\desk\computer\captura-overlay.png`
	escaped := strings.ReplaceAll(path, `\`, `\\`)
	got := parsePanelMessageDetails(`{"type":"capture_overlay","path":"` + escaped + `"}`)
	if got.kind != panelMessageCaptureOverlay || got.path != path {
		t.Fatalf("got (%v, %q), want (%v, %q)", got.kind, got.path, panelMessageCaptureOverlay, path)
	}
	for _, raw := range []string{
		`{"type":"capture_overlay"}`,
		`{"type":"capture_overlay","path":"relative.png"}`,
		`{"type":"capture_overlay","path":"C:\\Users\\x.txt"}`,
		`{"type":"capture_overlay","path":"C:\\` + strings.Repeat("x", panelCapturePathMax) + `.png"}`,
	} {
		if kind := parsePanelMessage(raw); kind != panelMessageNone {
			t.Errorf("parsePanelMessage(%.40q...) = %v, want ignored", raw, kind)
		}
	}
}

func TestParseDictateContinuous(t *testing.T) {
	oneShot := parsePanelMessageDetails(`{"type":"dictate_start"}`)
	if oneShot.kind != panelMessageDictateStart || oneShot.continuous {
		t.Fatalf("one-shot = %+v", oneShot)
	}
	live := parsePanelMessageDetails(`{"type":"dictate_start","continuous":true}`)
	if live.kind != panelMessageDictateStart || !live.continuous {
		t.Fatalf("continuous = %+v", live)
	}
	if kind := parsePanelMessage(`{"type":"dictate_pause"}`); kind != panelMessageDictatePause {
		t.Fatalf("pause = %v", kind)
	}
	if kind := parsePanelMessage(`{"type":"dictate_resume"}`); kind != panelMessageDictateResume {
		t.Fatalf("resume = %v", kind)
	}
}

func TestParsePanelMessageDetailsReady(t *testing.T) {
	tests := []struct {
		name string
		raw  string
		kind panelMessage
		boot string
	}{
		{"ready with boot", `{"type":"ready","boot":"6f4a1b2c"}`, panelMessageReady, "6f4a1b2c"},
		{"ready without boot", `{"type":"ready"}`, panelMessageReady, ""},
		{"ready boot trimmed", " {\"type\":\"ready\",\"boot\":\" x \"} ", panelMessageReady, "x"},
		{"ready oversized boot", `{"type":"ready","boot":"` + strings.Repeat("x", panelBootMaxLen+1) + `"}`, panelMessageReady, ""},
		{"drawer keeps no boot", `{"type":"drawer","open":true}`, panelMessageNone, ""},
		{"ready is case sensitive", `{"type":"Ready","boot":"x"}`, panelMessageNone, ""},
		{"unknown stays ignored", `{"type":"boot","boot":"x"}`, panelMessageNone, ""},
	}
	for _, tt := range tests {
		t.Run(tt.name, func(t *testing.T) {
			got := parsePanelMessageDetails(tt.raw)
			if got.kind != tt.kind || got.boot != tt.boot {
				t.Errorf("parsePanelMessageDetails(%q) = (%v, %q), want (%v, %q)",
					tt.raw, got.kind, got.boot, tt.kind, tt.boot)
			}
		})
	}
}

func TestDrawerMessageNoLongerDocks(t *testing.T) {
	// The web page now opens terminals as an in-panel view, so a stale
	// {type:"drawer"} document message must be inert: no panel resize exists
	// to react to it, and the parser maps it to the ignored kind.
	for _, raw := range []string{
		`{"type":"drawer","open":true}`,
		`{"type":"drawer","open":false}`,
	} {
		if got := parsePanelMessage(raw); got != panelMessageNone {
			t.Fatalf("parsePanelMessage(%q) = %v, want the ignored kind", raw, got)
		}
	}
	work := rect{X: 0, Y: 0, W: 1920, H: 1040}
	original := rect{X: 720, Y: 120, W: 460, H: 720}
	var geometry panelDockGeometry
	if got := geometry.toggleMaximize(original, work); got != work {
		t.Fatalf("maximize = %+v, want the work area", got)
	}
	if !geometry.maximized || geometry.restoreRect != original {
		t.Fatalf("maximize state = %+v, want restore rect %+v", geometry, original)
	}
	parsePanelMessage(`{"type":"drawer","open":true}`)
	if !geometry.maximized || geometry.restoreRect != original {
		t.Fatalf("a drawer message changed the native geometry: %+v", geometry)
	}
	if got := geometry.toggleMaximize(work, work); got != original {
		t.Fatalf("restore = %+v, want %+v", got, original)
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
	for _, fragment := range []string{`value.type === "hide"`, `value.type === "drag"`, `value.type === "maximize"`} {
		if !strings.Contains(script, fragment) {
			t.Errorf("init script is missing %q", fragment)
		}
	}
	if strings.Contains(script, "drawer") {
		t.Fatal("init script must no longer forward drawer messages")
	}
}

func TestPanelWindowStyle(t *testing.T) {
	base := panelWindowStyle(0)
	if base != wsPopup|wsThickFrame {
		t.Errorf("panel style = %#x, want only WS_POPUP|WS_THICKFRAME", base)
	}

	overlapped := panelWindowStyle(wsOverlappedWndow | wsVisible)
	want := uintptr(wsPopup | wsThickFrame | wsVisible)
	if overlapped != want {
		t.Errorf("panel style = %#x, want %#x (popup+thickframe+visible)", overlapped, want)
	}
	for _, bit := range []struct {
		name  string
		value uintptr
	}{
		{"caption", wsCaption},
		{"system menu", wsSysMenu},
		{"dialog frame", wsDlgFrame},
		{"border", wsBorder},
		{"minimize box", wsMinimizeBox},
		{"maximize box", wsMaximizeBox},
	} {
		if overlapped&bit.value != 0 {
			t.Errorf("panel style still carries the %s bit (%#x)", bit.name, bit.value)
		}
	}
}

func TestPanelNonClientThemeOptions(t *testing.T) {
	opts := panelNonClientThemeOptions()
	want := uint32(wtncaNoDrawCaption | wtncaNoDrawIcon | wtncaNoSysMenu)
	if opts.Flags != want {
		t.Errorf("theme flags = %#x, want %#x", opts.Flags, want)
	}
	if opts.Mask != opts.Flags {
		t.Errorf("theme mask = %#x, want the same bits as flags (%#x)", opts.Mask, opts.Flags)
	}
}

func TestPanelDwmAttributes(t *testing.T) {
	got := panelDwmAttributes(22621, true, true, true, panelBackdropMica)
	want := []panelDwmAttribute{
		{Attribute: dwmwaUseImmersiveDarkMode, Value: 1},
		{Attribute: dwmwaWindowCornerPreference, Value: dwmcpRound},
		{Attribute: dwmwaSystemBackdropType, Value: dwmsbtMainWindow},
		{Attribute: dwmwaCaptionColor, Value: dwmwaColorNone},
		{Attribute: dwmwaBorderColor, Value: panelBorderColor},
	}
	if !reflect.DeepEqual(got, want) {
		t.Fatalf("panelDwmAttributes(22621) = %+v, want %+v", got, want)
	}
	// The backdrop must never precede dark mode: DWM composes the material
	// from the window's dark variant.
	if got[0].Attribute != dwmwaUseImmersiveDarkMode {
		t.Error("dark mode must be the first attribute")
	}
}

func TestPanelDwmAttributesAcrylicSwitch(t *testing.T) {
	got := panelDwmAttributes(22621, true, true, true, panelBackdropAcrylic)
	var backdrop int32
	for _, attr := range got {
		if attr.Attribute == dwmwaSystemBackdropType {
			backdrop = attr.Value
		}
	}
	if backdrop != dwmsbtTransientWindow {
		t.Errorf("acrylic backdrop = %d, want DWMSBT_TRANSIENTWINDOW (%d)", backdrop, dwmsbtTransientWindow)
	}
}

func TestPanelDwmAttributesBuildGates(t *testing.T) {
	// Windows 10 20H1 knows dark mode only; no corners, backdrop or colors.
	old := panelDwmAttributes(19044, true, false, false, panelBackdropMica)
	want := []panelDwmAttribute{{Attribute: dwmwaUseImmersiveDarkMode, Value: 1}}
	if !reflect.DeepEqual(old, want) {
		t.Errorf("19044 attributes = %+v, want %+v", old, want)
	}

	// Windows 11 21H2 has corners and colors but no system backdrop.
	win11 := panelDwmAttributes(22000, true, true, false, panelBackdropMica)
	if len(win11) != 4 {
		t.Fatalf("22000 attributes = %+v, want dark+corners+caption+border", win11)
	}
	for _, attr := range win11 {
		if attr.Attribute == dwmwaSystemBackdropType {
			t.Error("22000 must not request a system backdrop")
		}
	}

	// A build without immersive dark mode gets an empty plan.
	if got := panelDwmAttributes(17762, false, false, false, panelBackdropMica); len(got) != 0 {
		t.Errorf("17762 attributes = %+v, want none", got)
	}
}

func TestPanelBackdropType(t *testing.T) {
	if got := panelBackdropType(panelBackdropMica); got != dwmsbtMainWindow {
		t.Errorf("mica = %d, want %d", got, dwmsbtMainWindow)
	}
	if got := panelBackdropType(panelBackdropAcrylic); got != dwmsbtTransientWindow {
		t.Errorf("acrylic = %d, want %d", got, dwmsbtTransientWindow)
	}
}
