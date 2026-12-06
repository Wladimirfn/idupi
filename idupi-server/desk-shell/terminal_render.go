package main

import "math"

// The terminal bookmark is tiny, so it uses a direct pure-Go raster rather than
// the bubble's animated water pipeline. Its palette and highlights derive from
// the same accent/liquid helpers; the Windows layer only uploads these
// premultiplied BGRA pixels with UpdateLayeredWindow.

type terminalTabOptions struct {
	State              terminalState
	Accent             rgba
	PanelOnBubbleRight bool
	PulsePhase         float64
}

var colTerminalCrashed = rgb(0xEF4444)
var colTerminalIdle = rgb(0x9CA3AF)

// terminalPulseAlpha is a soft 0.72..1.0 breathing light, never a blink.
func terminalPulseAlpha(phase float64) float64 {
	return 0.72 + 0.28*(0.5+0.5*math.Sin(phase))
}

func terminalLightColor(state terminalState, phase float64) rgba {
	switch state {
	case terminalStateCrashed:
		return colTerminalCrashed
	case terminalStateWorking:
		return withAlpha(colAmber, terminalPulseAlpha(phase))
	case terminalStateFinished:
		return colGreen
	default:
		return colTerminalIdle
	}
}

// terminalTabDistance is a rectangle with only the outer two corners rounded.
// The attachment side stays square and flush with the panel. panelOnRight
// mirrors which side is outer, exactly like terminalTabRect.
func terminalTabDistance(px, py, w, h, radius float64, panelOnRight bool) float64 {
	left, right := px < radius, px >= w-radius
	top, bottom := py < radius, py >= h-radius
	if (left || right) && (top || bottom) {
		rounded := (left && !panelOnRight) || (right && panelOnRight)
		if rounded {
			cx := radius
			if right {
				cx = w - radius
			}
			cy := radius
			if bottom {
				cy = h - radius
			}
			return math.Hypot(px-cx, py-cy) - radius
		}
	}
	return math.Max(math.Max(px-w, -px), math.Max(py-h, -py))
}

// renderTerminalTab returns premultiplied BGRA pixels. The glass uses the
// current shared accent; the aggregate light is painted last so its state ink
// stays exact and legible even at the 22 px logical width.
func renderTerminalTab(width, height int, opts terminalTabOptions) []byte {
	if width < 1 || height < 1 {
		return nil
	}
	out := make([]byte, width*height*4)
	accent := opts.Accent
	if accent.a <= 0 {
		accent = colIndigo
	}
	accent = withAlpha(accent, 1)
	palette := newLiquidPalette(1, accent)
	body := withAlpha(mix(palette.glassBody, mix(colObsidianBottom, accent, 0.30), 0.52), 0.84)
	rim := withAlpha(mix(accentLightFor(accent), colPureWhite, 0.24), 0.70)
	radius := math.Min(float64(width)*0.42, math.Max(3, float64(width)*0.32))
	w, h := float64(width), float64(height)
	dotRadius := math.Max(3, float64(width)*0.20)
	dotX, dotY := w/2, h/2
	light := terminalLightColor(opts.State, opts.PulsePhase)

	for y := 0; y < height; y++ {
		vertical := (float64(y) + 0.5) / h
		for x := 0; x < width; x++ {
			px, py := float64(x)+0.5, float64(y)+0.5
			d := terminalTabDistance(px, py, w, h, radius, opts.PanelOnBubbleRight)
			coverage := clamp01(0.5 - d)
			if coverage <= 0 {
				continue
			}
			gradient := mix(body, withAlpha(mix(body, colObsidianBottom, 0.24), body.a), vertical)
			pixel := over(rgba{}, gradient, coverage)
			if d > -1.35 {
				pixel = over(pixel, rim, coverage*clamp01((d+1.35)/1.35)*0.72)
			}
			// A quiet upper specular makes the small bookmark read as the same
			// glass family as the orb instead of a flat native button.
			dome := math.Hypot(px-w*0.32, py-h*0.12) / math.Max(w, h*0.32)
			if dome < 1 {
				pixel = over(pixel, withAlpha(colPureWhite, 0.16*(1-dome)), coverage)
			}
			dotDistance := math.Hypot(px-dotX, py-dotY)
			pixel = over(pixel, withAlpha(colObsidianBottom, 0.82), edgeCoverage(dotDistance, dotRadius+1.35))
			pixel = over(pixel, light, edgeCoverage(dotDistance, dotRadius))
			writePremulRGBA(out[(y*width+x)*4:], pixel)
		}
	}
	return out
}
