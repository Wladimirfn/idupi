package main

import (
	"bytes"
	"fmt"
	"image"
	"image/color"
	"image/png"
	"math"
	"os"
	"path/filepath"
	"testing"
)

func pixelAt(bgra []byte, size, x, y int) (r, g, b, a byte) {
	i := (y*size + x) * 4
	return bgra[i+2], bgra[i+1], bgra[i+0], bgra[i+3]
}

func TestRenderBubbleSizeAndTransparency(t *testing.T) {
	const size = 64
	bgra := renderBubble(size, bubbleOptions{Shadow: true})
	if len(bgra) != size*size*4 {
		t.Fatalf("len = %d, want %d", len(bgra), size*size*4)
	}
	for _, corner := range [][2]int{{0, 0}, {size - 1, 0}, {0, size - 1}, {size - 1, size - 1}} {
		_, _, _, a := pixelAt(bgra, size, corner[0], corner[1])
		if a != 0 {
			t.Errorf("corner %v alpha = %d, want 0", corner, a)
		}
	}
	// The upper half sits above the wave crest: the glass is translucent there.
	_, _, _, glassA := pixelAt(bgra, size, size/2, size/4)
	if glassA == 0 || glassA == 255 {
		t.Fatalf("glass alpha = %d, want translucent glass", glassA)
	}
	// Deep inside the water the body becomes denser.
	_, _, _, waterA := pixelAt(bgra, size, size/2, size*3/4)
	if waterA <= glassA {
		t.Errorf("water alpha = %d, want more than the glass %d", waterA, glassA)
	}
}

func TestRenderBubbleRingIsIndigo(t *testing.T) {
	const size = 100
	bgra := renderBubble(size, bubbleOptions{})
	// Walk into the circle from the left and find the first opaque pixel: it
	// must be the indigo ring, not the translucent glass.
	for x := 0; x < size/2; x++ {
		r, g, b, a := pixelAt(bgra, size, x, size/2)
		if a < 200 {
			continue
		}
		if b < 150 || r > 160 || g > 160 {
			t.Fatalf("first opaque pixel at x=%d = rgb(%d,%d,%d)", x, r, g, b)
		}
		return
	}
	t.Fatal("no opaque ring pixel found")
}

func TestRenderBubbleBadge(t *testing.T) {
	const size = 120
	without := renderBubble(size, bubbleOptions{})
	// Inside the badge, below-right of the digits and away from the dome light.
	bxFrac, byFrac := 0.835, 0.285
	bx := int(float64(size) * bxFrac)
	by := int(float64(size) * byFrac)
	r0, _, _, _ := pixelAt(without, size, bx, by)
	with := renderBubble(size, bubbleOptions{Unread: 4})
	r1, g1, _, _ := pixelAt(with, size, bx, by)
	if r0 > 80 {
		t.Fatalf("badge area without unread should be dark, got r=%d", r0)
	}
	if r1 < 180 || g1 > 130 {
		t.Errorf("badge should be red, got rgb(%d,%d)", r1, g1)
	}
}

func TestRenderBubbleStatusDot(t *testing.T) {
	const size = 120
	online := renderBubble(size, bubbleOptions{Status: serverOnline})
	offline := renderBubble(size, bubbleOptions{Status: serverOffline})
	x, y := int(float64(size)*0.775), int(float64(size)*0.775)
	rOnline, gOnline, _, _ := pixelAt(online, size, x, y)
	rOffline, gOffline, _, _ := pixelAt(offline, size, x, y)
	if rOnline == rOffline && gOnline == gOffline {
		t.Fatalf("status dot should recolour the pixel (online=%d,%d offline=%d,%d)", rOnline, gOnline, rOffline, gOffline)
	}
	if rOffline < 150 || gOffline < 80 {
		t.Errorf("offline dot should be amber, got rgb(%d,%d)", rOffline, gOffline)
	}
}

// ringSample returns the pixel at the middle of the ring band on the left.
func ringSample(bgra []byte, size int) (r, g, b, a byte) {
	radius := float64(size) * bubbleRadiusFactor
	ringWidth := math.Max(bubbleRimWidthMin, float64(size)*bubbleRimWidthFactor)
	x := int(float64(size)/2 - (radius - ringWidth/2))
	return pixelAt(bgra, size, x, size/2)
}

func TestRenderBubbleStateRingColours(t *testing.T) {
	const size = 120
	ready := renderBubble(size, bubbleOptions{State: bubbleReady})
	working := renderBubble(size, bubbleOptions{State: bubbleWorking})
	needsYou := renderBubble(size, bubbleOptions{State: bubbleNeedsYou})
	unavailable := renderBubble(size, bubbleOptions{State: bubbleUnavailable})

	rr, rg, rb, ra := ringSample(ready, size)
	if ra < 200 || rb < 150 || rr > 160 || rg > 160 {
		t.Errorf("ready ring = rgba(%d,%d,%d,%d), want indigo", rr, rg, rb, ra)
	}
	wr, wg, wb, _ := ringSample(working, size)
	if wb < 150 || wr <= rr || wg <= rg {
		t.Errorf("working ring = rgb(%d,%d,%d), want the accent's light tone", wr, wg, wb)
	}
	nr, ng, nb, _ := ringSample(needsYou, size)
	if nr < 200 || ng < 120 || nb > 80 {
		t.Errorf("needs-you ring = rgb(%d,%d,%d), want amber", nr, ng, nb)
	}
	_, _, _, ua := ringSample(unavailable, size)
	if ua >= 200 {
		t.Errorf("unavailable ring alpha = %d, want a muted ring", ua)
	}
}

func TestRingFollowsTheThemeAccent(t *testing.T) {
	cobalt := presetAccents["COBALT"]
	want := ringColorFor(bubbleOptions{State: bubbleReady, Accent: cobalt})
	if want != cobalt {
		t.Errorf("ready ring = %+v, want the theme accent %+v", want, cobalt)
	}
	work := ringColorFor(bubbleOptions{State: bubbleWorking, Accent: cobalt})
	if work != accentLightFor(cobalt) {
		t.Errorf("working ring = %+v, want the accent light %+v", work, accentLightFor(cobalt))
	}
	// The semantic state inks do not follow the theme.
	if got := ringColorFor(bubbleOptions{State: bubbleNeedsYou, Accent: cobalt}); got != colAmber {
		t.Errorf("needs-you ring = %+v, want amber", got)
	}
	if got := ringColorFor(bubbleOptions{State: bubbleControlling, Accent: cobalt}); got != colControl {
		t.Errorf("controlling ring = %+v, want sky", got)
	}
}

func TestReadyWaterTakesTheThemeAccent(t *testing.T) {
	const size = 120
	coral := presetAccents["CORAL"]
	themed := renderBubble(size, bubbleOptions{State: bubbleReady, Accent: coral})
	indigo := renderBubble(size, bubbleOptions{State: bubbleReady})
	// Deep inside the water the body is the accent-led fill: coral is red-led,
	// indigo is blue-led.
	tr, _, tb, _ := pixelAt(themed, size, size/2, size*3/4)
	ir, _, ib, _ := pixelAt(indigo, size, size/2, size*3/4)
	if tr <= tb {
		t.Errorf("coral water = r:%d b:%d, want a red-led body", tr, tb)
	}
	if ib <= ir {
		t.Errorf("default water = r:%d b:%d, want the indigo body", ir, ib)
	}
	if palette := newLiquidPalette(1, coral); palette.frontDeep == newLiquidPalette(1, colIndigo).frontDeep {
		t.Error("the water palette ignored the theme accent")
	}
}

func TestRenderBubbleWaterLevelFollowsState(t *testing.T) {
	const size = 120
	ready := renderBubble(size, bubbleOptions{State: bubbleReady})
	unavailable := renderBubble(size, bubbleOptions{State: bubbleUnavailable})
	// y = 80 sits inside the ready water but above the drained surface.
	_, _, _, readyA := pixelAt(ready, size, size/2, 80)
	_, _, _, goneA := pixelAt(unavailable, size, size/2, 80)
	if readyA <= goneA+20 {
		t.Errorf("ready water alpha = %d, drained = %d: the drained orb should be emptier", readyA, goneA)
	}
}

func TestRenderBubbleWorkingFillIsFuller(t *testing.T) {
	const size = 120
	ready := renderBubble(size, bubbleOptions{State: bubbleReady})
	working := renderBubble(size, bubbleOptions{State: bubbleWorking})
	// y = 43% is above the ready wave crest and below the working surface.
	frac := 0.43
	y := int(float64(size) * frac)
	_, _, _, readyA := pixelAt(ready, size, size/2, y)
	_, _, _, workingA := pixelAt(working, size, size/2, y)
	if workingA <= readyA {
		t.Errorf("working water alpha = %d, ready = %d: working should sit fuller", workingA, readyA)
	}
}

func TestRenderBubbleTrustMark(t *testing.T) {
	const size = 120
	plain := renderBubble(size, bubbleOptions{})
	trust := renderBubble(size, bubbleOptions{Trust: true})
	// The bolt is centred at (0.30, 0.70) of the sprite.
	x, y := int(float64(size)*0.30), int(float64(size)*0.70)
	pr, pg, pb, _ := pixelAt(plain, size, x, y)
	tr, tg, tb, _ := pixelAt(trust, size, x, y)
	if tr < 190 || tg < 100 || tb > 90 {
		t.Errorf("trust bolt = rgb(%d,%d,%d), want amber", tr, tg, tb)
	}
	if pr == tr && pg == tg && pb == tb {
		t.Error("trust mark did not change the pixel")
	}
}

func TestReadyFrameHasAlphaCoverage(t *testing.T) {
	const size = 120
	r := newBubbleRenderer(size, bubbleOptions{State: bubbleReady, Shadow: true})
	dst := make([]byte, size*size*4)
	snap := liquidSnapshot{SecondaryPhase: 1.9, AmbientPhase: 0.6, FillLevel: liquidCalmFill}
	r.renderIntoPremultiplied(dst, snap, 1)

	visible := 0
	var maxA byte
	for i := 3; i < len(dst); i += 4 {
		if dst[i] > 0 {
			visible++
		}
		if dst[i] > maxA {
			maxA = dst[i]
		}
	}
	t.Logf("ready frame: %d/%d pixels with alpha>0, max alpha=%d", visible, size*size, maxA)
	// The upload path hands these exact bytes to UpdateLayeredWindow; a frame
	// with little or no coverage would leave the layered window empty.
	if visible < 6000 {
		t.Errorf("only %d of %d pixels have alpha>0; the ready frame would be invisible", visible, size*size)
	}
	if maxA < 150 {
		t.Errorf("max alpha = %d; the frame would be too faint to see", maxA)
	}
	centre := ((size/2)*size + size/2) * 4
	if dst[centre+3] == 0 {
		t.Error("centre pixel is fully transparent")
	}
}

func TestUnpremultiplyBGRA(t *testing.T) {
	px := []byte{100, 50, 25, 128, 255, 255, 255, 0, 10, 20, 30, 255}
	unpremultiplyBGRA(px)
	// 100*255/128 = 199.2, 50*255/128 = 99.6, 25*255/128 = 49.8.
	if px[0] != 199 || px[1] != 100 || px[2] != 50 {
		t.Errorf("unpremultiplied = %v", px[:4])
	}
	if px[3] != 128 {
		t.Errorf("alpha changed to %d", px[3])
	}
	if px[4] != 0 || px[5] != 0 || px[6] != 0 || px[7] != 0 {
		t.Errorf("transparent pixel kept colour: %v", px[4:8])
	}
	if px[8] != 10 || px[9] != 20 || px[10] != 30 || px[11] != 255 {
		t.Errorf("opaque pixel changed: %v", px[8:12])
	}
}

func TestBadgeText(t *testing.T) {
	cases := map[int]string{0: "", 1: "1", 9: "9", 10: "10", 42: "42", 150: "99"}
	for n, want := range cases {
		if got := badgeText(n); got != want {
			t.Errorf("badgeText(%d) = %q, want %q", n, got, want)
		}
	}
}

func TestRenderIcon(t *testing.T) {
	icon := renderIcon(32)
	if len(icon) != 32*32*4 {
		t.Fatalf("len = %d", len(icon))
	}
	_, _, _, a := pixelAt(icon, 32, 0, 0)
	if a != 0 {
		t.Errorf("icon corner alpha = %d", a)
	}
}

func TestBreathIndexBounds(t *testing.T) {
	if got := breathIndex(breathMin); got != 0 {
		t.Errorf("breathIndex(min) = %d", got)
	}
	if got := breathIndex(1); got != breathSteps-1 {
		t.Errorf("breathIndex(1) = %d", got)
	}
	if got := breathIndex(2); got != breathSteps-1 {
		t.Errorf("breathIndex(2) = %d", got)
	}
	if got := breathIndex(0); got != 0 {
		t.Errorf("breathIndex(0) = %d", got)
	}
	for i := 0; i < breathSteps; i++ {
		if scaled := breathScaleAt(i); breathIndex(scaled) != i {
			t.Errorf("breath round-trip at %d: scale %v -> %d", i, scaled, breathIndex(scaled))
		}
	}
}

func TestFillTargetForState(t *testing.T) {
	cases := map[bubbleState]float64{
		bubbleReady:       liquidCalmFill,
		bubbleWorking:     liquidActiveFill + 0.03,
		bubbleNeedsYou:    liquidActiveFill,
		bubbleControlling: liquidActiveFill + 0.03,
		bubbleUnavailable: liquidDrainedFill,
	}
	for state, want := range cases {
		if got := fillTargetForState(state); !near(got, want, liquidEpsilon) {
			t.Errorf("fillTargetForState(%d) = %v, want %v", state, got, want)
		}
	}
}

func BenchmarkRenderFrame(b *testing.B) {
	const size = 75 // 60 logical px at 125% scaling
	r := newBubbleRenderer(size, bubbleOptions{State: bubbleWorking, Shadow: true})
	dst := make([]byte, size*size*4)
	snap := liquidSnapshot{
		PrimaryPhase:   1.2,
		SecondaryPhase: 3.1,
		AmbientPhase:   2.0,
		FillLevel:      liquidActiveFill + 0.03,
		TiltRadians:    0.05,
		RippleEnergy:   0.35,
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		r.renderIntoPremultiplied(dst, snap, 1)
	}
}

func BenchmarkRenderFrameIdle(b *testing.B) {
	const size = 75
	r := newBubbleRenderer(size, bubbleOptions{State: bubbleReady, Shadow: true})
	dst := make([]byte, size*size*4)
	snap := liquidSnapshot{
		SecondaryPhase: 1.9,
		AmbientPhase:   0.6,
		FillLevel:      liquidCalmFill,
	}
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		r.renderIntoPremultiplied(dst, snap, 1)
	}
}

func BenchmarkBuildBase(b *testing.B) {
	r := newBubbleRenderer(75, bubbleOptions{State: bubbleReady, Shadow: true, Status: serverOffline, Unread: 6})
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		r.buildBase(1)
	}
}

func TestRenderBubble60AlphaCoverage(t *testing.T) {
	const size = 60
	r := newBubbleRenderer(size, bubbleOptions{State: bubbleReady, Shadow: true, Logo: true})
	dst := make([]byte, size*size*4)
	snap := liquidSnapshot{SecondaryPhase: 1.9, AmbientPhase: 0.6, FillLevel: liquidCalmFill}
	r.renderIntoPremultiplied(dst, snap, 1)

	visible := 0
	var maxA byte
	for i := 3; i < len(dst); i += 4 {
		if dst[i] > 0 {
			visible++
		}
		if dst[i] > maxA {
			maxA = dst[i]
		}
	}
	t.Logf("60 px ready frame: %d/%d pixels with alpha>0, max alpha=%d", visible, size*size, maxA)
	// The disc alone covers ~2240 px at this radius; the shadow and the badge
	// add more, and the whole frame is what UpdateLayeredWindow uploads.
	if visible < 1800 {
		t.Errorf("only %d of %d pixels have alpha>0; the 60 px frame would look empty", visible, size*size)
	}
	if maxA < 150 {
		t.Errorf("max alpha = %d; the 60 px frame would be too faint", maxA)
	}
	centre := ((size/2)*size + size/2) * 4
	if dst[centre+3] == 0 {
		t.Error("centre pixel is fully transparent")
	}
}

func TestRenderBubble60LogoIsPresent(t *testing.T) {
	const size = 60
	logo := renderBubble(size, bubbleOptions{State: bubbleReady, Shadow: true, Logo: true})
	plain := renderBubble(size, bubbleOptions{State: bubbleReady, Shadow: true})
	box := logoBoxSize(size)
	left, top := (size-box)/2, (size-box)/2

	markPixels := func(bgra []byte) int {
		count := 0
		for y := top; y < top+box; y++ {
			for x := left; x < left+box; x++ {
				r, g, b, a := pixelAt(bgra, size, x, y)
				if a > 190 && r > 215 && g > 215 && b > 215 {
					count++
				}
			}
		}
		return count
	}
	with, without := markPixels(logo), markPixels(plain)
	if with < 40 {
		t.Fatalf("logo pixels = %d, want the IDUPI mark drawn", with)
	}
	if without >= with/4 {
		t.Errorf("plain sprite already had %d near-white pixels; the logo is not distinguishable", without)
	}
	r, g, b, a := pixelAt(logo, size, size/2, size/2)
	if a < 150 || r < 200 || g < 200 || b < 200 {
		t.Errorf("logo centre rgba = (%d,%d,%d,%d), want white mark ink", r, g, b, a)
	}
}

func TestRenderBubble60StateRingColours(t *testing.T) {
	const size = 60
	ready := renderBubble(size, bubbleOptions{State: bubbleReady, Logo: true})
	working := renderBubble(size, bubbleOptions{State: bubbleWorking, Logo: true})
	needsYou := renderBubble(size, bubbleOptions{State: bubbleNeedsYou, Logo: true})
	unavailable := renderBubble(size, bubbleOptions{State: bubbleUnavailable, Logo: true})

	rr, rg, rb, ra := ringSample(ready, size)
	if ra < 200 || rb < 150 || rr > 160 || rg > 160 {
		t.Errorf("60 px ready ring = rgba(%d,%d,%d,%d), want indigo", rr, rg, rb, ra)
	}
	wr, wg, wb, _ := ringSample(working, size)
	if wb < 150 || wr <= rr || wg <= rg {
		t.Errorf("60 px working ring = rgb(%d,%d,%d), want the lighter #818CF8", wr, wg, wb)
	}
	nr, ng, nb, _ := ringSample(needsYou, size)
	if nr < 200 || ng < 120 || nb > 80 {
		t.Errorf("60 px needs-you ring = rgb(%d,%d,%d), want amber", nr, ng, nb)
	}
	_, _, _, ua := ringSample(unavailable, size)
	if ua >= 200 {
		t.Errorf("60 px unavailable ring alpha = %d, want muted", ua)
	}
}

func TestDockedBubbleKeepsTheBadgeOnTheVisibleHalf(t *testing.T) {
	const size = 60
	reddestX := func(opts bubbleOptions) int {
		bgra := renderBubble(size, opts)
		bestX, best := -1, 0.0
		for y := 0; y < size; y++ {
			for x := 0; x < size; x++ {
				r, g, b, a := pixelAt(bgra, size, x, y)
				if a < 180 {
					continue
				}
				score := float64(r) - float64(g)*0.5 - float64(b)*0.5
				if score > best {
					best, bestX = score, x
				}
			}
		}
		return bestX
	}
	normal := reddestX(bubbleOptions{State: bubbleReady, Unread: 3, Logo: true})
	mirrored := reddestX(bubbleOptions{State: bubbleReady, Unread: 3, Logo: true, DockRight: true})
	if normal <= size/2 {
		t.Errorf("undocked badge x = %d, want the right half", normal)
	}
	if mirrored >= size/2 {
		t.Errorf("right-docked badge x = %d, want the visible left half", mirrored)
	}
}

// TestRenderPreview writes the sprite frames as PNGs when IDUPI_SPRITE_PREVIEW
// points at a directory. It is skipped otherwise, so a normal run never touches
// disk outside t.TempDir. Both the real 100% size (60 px) and the 125% one
// (90 px) are dumped, three frames per state, plus a dock sheet that shows the
// peeking half circle at each edge.
func TestRenderPreview(t *testing.T) {
	dir := os.Getenv("IDUPI_SPRITE_PREVIEW")
	if dir == "" {
		t.Skip("set IDUPI_SPRITE_PREVIEW to a directory to dump previews")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	specs := []struct {
		name  string
		opts  bubbleOptions
		panel bool
	}{
		{"ready", bubbleOptions{State: bubbleReady, Shadow: true, Logo: true}, false},
		{"ready-hover", bubbleOptions{State: bubbleReady, Shadow: true, Logo: true, Hover: true}, false},
		{"working", bubbleOptions{State: bubbleWorking, Shadow: true, Logo: true}, false},
		{"needs-you", bubbleOptions{State: bubbleNeedsYou, Shadow: true, Logo: true, Unread: 3}, false},
		{"controlling", bubbleOptions{State: bubbleControlling, Shadow: true, Logo: true}, false},
		{"unavailable", bubbleOptions{State: bubbleUnavailable, Shadow: true, Logo: true, Status: serverOffline}, false},
		{"trust", bubbleOptions{State: bubbleReady, Shadow: true, Logo: true, Trust: true}, false},
		{"panel-open", bubbleOptions{State: bubbleReady, Shadow: true, Logo: true}, true},
		{"docked-right", bubbleOptions{State: bubbleNeedsYou, Shadow: true, Logo: true, Unread: 3, DockRight: true}, false},
	}
	for _, size := range []int{60, 90} {
		for _, spec := range specs {
			r := newBubbleRenderer(size, spec.opts)
			target := fillTargetForState(spec.opts.State)
			if spec.panel {
				target = liquidDrainedFill
			}
			physics := newLiquidPhysics(target)
			for frame := 1; frame <= 3; frame++ {
				if frame > 1 {
					physics.step(0.35, calmFactorFor(spec.opts, spec.panel))
				}
				path := filepath.Join(dir, fmt.Sprintf("bubble-%s-%d-%dpx.png", spec.name, frame, size))
				writePNG(t, path, size, r.renderFrame(physics.snapshot(), 1))
			}
		}
	}
	writePNG(t, filepath.Join(dir, "icon.png"), 64, renderIcon(64))
	writeDockSheet(t, filepath.Join(dir, "dock-sheet-60px.png"), 60)
}

// writeDockSheet composes the four edge situations over a dark strip so the
// half-visible dock and the badge side can be judged by eye.
func writeDockSheet(t *testing.T, path string, size int) {
	t.Helper()
	const pad = 10
	rows := 4
	width := size*2 + pad*2
	height := rows*size + (rows+1)*pad
	img := image.NewNRGBA(image.Rect(0, 0, width, height))
	for y := 0; y < height; y++ {
		for x := 0; x < width; x++ {
			img.SetNRGBA(x, y, color.NRGBA{R: 0x14, G: 0x1A, B: 0x2B, A: 255})
		}
	}
	workLeft, workRight := pad, pad+size*2
	edge := color.NRGBA{R: 0x5A, G: 0x66, B: 0x7A, A: 255}
	for y := 0; y < height; y++ {
		for _, x := range []int{workLeft, workRight} {
			img.SetNRGBA(x, y, edge)
		}
	}
	normal := renderBubble(size, bubbleOptions{State: bubbleNeedsYou, Shadow: true, Logo: true, Unread: 3})
	docked := renderBubble(size, bubbleOptions{State: bubbleNeedsYou, Shadow: true, Logo: true, Unread: 3, DockRight: true})
	peek := int(dockPeekFraction * float64(size))
	blitSprite(img, size, normal, workLeft, pad)
	blitSprite(img, size, normal, workLeft-peek, pad+size+pad)
	blitSprite(img, size, docked, workRight-peek, pad+2*(size+pad))
	blitSprite(img, size, normal, workRight-size, pad+3*(size+pad))
	writeNRGBA(t, path, img)
}

func blitSprite(dst *image.NRGBA, size int, bgra []byte, x0, y0 int) {
	bounds := dst.Bounds()
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			i := (y*size + x) * 4
			a := float64(bgra[i+3]) / 255
			if a <= 0 {
				continue
			}
			dx, dy := x0+x, y0+y
			if dx < 0 || dy < 0 || dx >= bounds.Dx() || dy >= bounds.Dy() {
				continue
			}
			base := dst.NRGBAAt(dx, dy)
			inv := 1 - a
			dst.SetNRGBA(dx, dy, color.NRGBA{
				R: uint8(math.Round(float64(bgra[i+2])*a + float64(base.R)*inv)),
				G: uint8(math.Round(float64(bgra[i+1])*a + float64(base.G)*inv)),
				B: uint8(math.Round(float64(bgra[i+0])*a + float64(base.B)*inv)),
				A: 255,
			})
		}
	}
}

func writePNG(t *testing.T, path string, size int, bgra []byte) {
	t.Helper()
	img := image.NewNRGBA(image.Rect(0, 0, size, size))
	for y := 0; y < size; y++ {
		for x := 0; x < size; x++ {
			i := (y*size + x) * 4
			img.SetNRGBA(x, y, color.NRGBA{R: bgra[i+2], G: bgra[i+1], B: bgra[i+0], A: bgra[i+3]})
		}
	}
	writeNRGBA(t, path, img)
}

func writeNRGBA(t *testing.T, path string, img *image.NRGBA) {
	t.Helper()
	var buf bytes.Buffer
	if err := png.Encode(&buf, img); err != nil {
		t.Fatal(err)
	}
	if err := os.WriteFile(path, buf.Bytes(), 0o644); err != nil {
		t.Fatal(err)
	}
}

func TestRenderBubbleControllingRing(t *testing.T) {
	const size = 100
	normal := renderBubble(size, bubbleOptions{})
	controlling := renderBubble(size, bubbleOptions{State: bubbleControlling})
	if string(normal) == string(controlling) {
		t.Fatal("the controlling state must repaint the bubble")
	}
	// Walk into the ring from the left: the controlling ring is sky blue.
	for x := 0; x < size/2; x++ {
		r, g, b, a := pixelAt(controlling, size, x, size/2)
		if a < 200 {
			continue
		}
		if b < 180 || g < 140 || r > 150 {
			t.Fatalf("controlling ring at x=%d = rgb(%d,%d,%d)", x, r, g, b)
		}
		return
	}
	t.Fatal("no opaque controlling ring pixel found")
}
