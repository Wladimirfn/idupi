package main

import (
	"math"
	"testing"
)

func TestTerminalLightColorsAndPrecedenceInk(t *testing.T) {
	tests := []struct {
		state terminalState
		want  rgba
	}{
		{state: terminalStateNone, want: rgb(0x9CA3AF)},
		{state: terminalStateIdle, want: rgb(0x9CA3AF)},
		{state: terminalStateFinished, want: rgb(0x22C55E)},
		{state: terminalStateCrashed, want: rgb(0xEF4444)},
	}
	for _, tt := range tests {
		if got := terminalLightColor(tt.state, 0); got != tt.want {
			t.Errorf("terminalLightColor(%v) = %+v, want %+v", tt.state, got, tt.want)
		}
	}
	working := terminalLightColor(terminalStateWorking, math.Pi/2)
	if working.r != colAmber.r || working.g != colAmber.g || working.b != colAmber.b {
		t.Fatalf("working ink = %+v, want amber", working)
	}
	if working.a < 0.6 || working.a > 1 {
		t.Fatalf("working alpha = %v, want a soft opaque pulse", working.a)
	}
}

func TestTerminalPulseIsSoftAndBounded(t *testing.T) {
	minSeen, maxSeen := 1.0, 0.0
	for step := 0; step <= 100; step++ {
		alpha := terminalPulseAlpha(float64(step) / 100 * 2 * math.Pi)
		if alpha < 0.6 || alpha > 1 {
			t.Fatalf("pulse alpha = %v, want [0.6,1]", alpha)
		}
		minSeen = math.Min(minSeen, alpha)
		maxSeen = math.Max(maxSeen, alpha)
	}
	if maxSeen-minSeen < 0.2 {
		t.Fatalf("pulse range = %v, want a visible but soft change", maxSeen-minSeen)
	}
}

func TestRenderTerminalTabRoundsOnlyTheOuterCorners(t *testing.T) {
	const w, h = 22, 64
	for _, tt := range []struct {
		name         string
		onRight      bool
		transparentX int
		opaqueX      int
	}{
		{name: "left outer corners", onRight: false, transparentX: 0, opaqueX: w - 1},
		{name: "right outer corners", onRight: true, transparentX: w - 1, opaqueX: 0},
	} {
		t.Run(tt.name, func(t *testing.T) {
			frame := renderTerminalTab(w, h, terminalTabOptions{State: terminalStateCrashed, Accent: colIndigo, PanelOnBubbleRight: tt.onRight})
			if len(frame) != w*h*4 {
				t.Fatalf("frame length = %d, want %d", len(frame), w*h*4)
			}
			if alpha := frame[(0*w+tt.transparentX)*4+3]; alpha != 0 {
				t.Fatalf("outer corner alpha = %d, want transparent", alpha)
			}
			if alpha := frame[(0*w+tt.opaqueX)*4+3]; alpha == 0 {
				t.Fatal("attachment corner must remain square and opaque")
			}
			centre := ((h/2)*w + w/2) * 4
			if frame[centre+2] != 0xEF || frame[centre+1] != 0x44 || frame[centre+0] != 0x44 {
				t.Fatalf("centre light BGRA = %v, want #EF4444", frame[centre:centre+4])
			}
			for i := 0; i < len(frame); i += 4 {
				if frame[i] > frame[i+3] || frame[i+1] > frame[i+3] || frame[i+2] > frame[i+3] {
					t.Fatalf("pixel %d is not premultiplied: %v", i/4, frame[i:i+4])
				}
			}
		})
	}
}

func TestRenderTerminalTabUsesGreyEmptyLightAndThemeAccent(t *testing.T) {
	const w, h = 22, 64
	empty := renderTerminalTab(w, h, terminalTabOptions{State: terminalStateNone, Accent: colIndigo})
	centre := ((h/2)*w + w/2) * 4
	if empty[centre+2] != 0x9C || empty[centre+1] != 0xA3 || empty[centre+0] != 0xAF {
		t.Fatalf("empty light BGRA = %v, want #9CA3AF", empty[centre:centre+4])
	}
	indigo := renderTerminalTab(w, h, terminalTabOptions{State: terminalStateIdle, Accent: colIndigo})
	coral := renderTerminalTab(w, h, terminalTabOptions{State: terminalStateIdle, Accent: presetAccents["CORAL"]})
	if string(indigo) == string(coral) {
		t.Fatal("theme accent did not change the tab glass")
	}
}
