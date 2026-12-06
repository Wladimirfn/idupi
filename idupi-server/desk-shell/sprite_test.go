package main

import (
	"bytes"
	"fmt"
	"image"
	"image/color"
	"image/png"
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
	ringWidth := float64(size)*0.013 + 1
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
		t.Errorf("working ring = rgb(%d,%d,%d), want the lighter #818CF8", wr, wg, wb)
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
	const size = 150 // 120 logical px at 125% scaling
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
	const size = 150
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
	r := newBubbleRenderer(150, bubbleOptions{State: bubbleReady, Shadow: true, Status: serverOffline, Unread: 6})
	b.ReportAllocs()
	b.ResetTimer()
	for i := 0; i < b.N; i++ {
		r.buildBase(1)
	}
}

// TestRenderPreview writes the sprite frames as PNGs when IDUPI_SPRITE_PREVIEW
// points at a directory. It is skipped otherwise, so a normal run never touches
// disk outside t.TempDir. Three frames per state show the liquid moving.
func TestRenderPreview(t *testing.T) {
	dir := os.Getenv("IDUPI_SPRITE_PREVIEW")
	if dir == "" {
		t.Skip("set IDUPI_SPRITE_PREVIEW to a directory to dump previews")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	const size = 240
	specs := []struct {
		name  string
		opts  bubbleOptions
		panel bool
	}{
		{"ready", bubbleOptions{State: bubbleReady, Shadow: true}, false},
		{"ready-hover", bubbleOptions{State: bubbleReady, Shadow: true, Hover: true}, false},
		{"working", bubbleOptions{State: bubbleWorking, Shadow: true}, false},
		{"needs-you", bubbleOptions{State: bubbleNeedsYou, Shadow: true, Unread: 3}, false},
		{"controlling", bubbleOptions{State: bubbleControlling, Shadow: true}, false},
		{"unavailable", bubbleOptions{State: bubbleUnavailable, Shadow: true, Status: serverOffline}, false},
		{"trust", bubbleOptions{State: bubbleReady, Shadow: true, Trust: true}, false},
		{"panel-open", bubbleOptions{State: bubbleReady, Shadow: true}, true},
	}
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
			path := filepath.Join(dir, fmt.Sprintf("bubble-%s-%d.png", spec.name, frame))
			writePNG(t, path, size, r.renderFrame(physics.snapshot(), 1))
		}
	}
	writePNG(t, filepath.Join(dir, "icon.png"), 64, renderIcon(64))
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
