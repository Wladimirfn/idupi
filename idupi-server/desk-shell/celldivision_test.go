package main

import (
	"image"
	"image/color"
	"math"
	"os"
	"path/filepath"
	"testing"
)

// testCellSpec is the realistic desktop geometry: a 60 px bubble at the left
// side of a 1920×1080 work area with the 460×720 panel beside it, exactly as
// anchoredPanelRect places it (8 px gap, interpolated top).
func testCellSpec(dir cellDirection) cellSpec {
	return cellSpec{
		Direction: dir,
		Bubble:    rect{X: 400, Y: 300, W: 60, H: 60},
		Panel:     rect{X: 468, Y: 106, W: 460, H: 720},
		DPI:       96,
	}
}

func TestCellTimeline(t *testing.T) {
	open := cellTimelineFor(cellSplit)
	if open.Duration != 0.380 {
		t.Errorf("open duration = %v, want 0.380", open.Duration)
	}
	if open.Pinch != cellOpenPinch || open.Reveal != cellOpenReveal || open.Merge != -1 {
		t.Errorf("open timeline = %+v", open)
	}
	if !(open.Pinch < open.Reveal) {
		t.Error("the pinch must happen before the panel is revealed")
	}
	closeTimeline := cellTimelineFor(cellMerge)
	if closeTimeline.Duration != 0.320 {
		t.Errorf("close duration = %v, want 0.320", closeTimeline.Duration)
	}
	if closeTimeline.Merge != cellCloseMerge || closeTimeline.Pinch != -1 || closeTimeline.Reveal != -1 {
		t.Errorf("close timeline = %+v", closeTimeline)
	}
}

func TestCellAnimationAllowed(t *testing.T) {
	cases := []struct {
		animations, overlay, want bool
	}{
		{true, true, true},
		{false, true, false},
		{true, false, false},
		{false, false, false},
	}
	for _, tc := range cases {
		if got := cellAnimationAllowed(tc.animations, tc.overlay); got != tc.want {
			t.Errorf("allowed(%v, %v) = %v, want %v", tc.animations, tc.overlay, got, tc.want)
		}
	}
}

func TestCellBoundsCoverUnionAndNegativeOrigins(t *testing.T) {
	bubble := rect{X: -30, Y: 100, W: 60, H: 60}
	panel := rect{X: -30, Y: -500, W: 460, H: 720}
	b := cellBoundsFor(bubble, panel, 120)
	if !b.valid() {
		t.Fatalf("bounds invalid: %+v", b)
	}
	if b.X > bubble.X || b.Y > panel.Y {
		t.Errorf("bounds do not include the union: %+v", b)
	}
	if b.X+b.W < panel.X+panel.W || b.Y+b.H < bubble.Y+bubble.H {
		t.Errorf("bounds do not include the union: %+v", b)
	}
	margin := cellLogicalScale(120, cellBoundsMargin)
	if want := bubble.X - margin; b.X != want {
		t.Errorf("left margin = %d, want %d", b.X, want)
	}
	if got := cellBoundsFor(rect{}, panel, 96); got.valid() {
		t.Errorf("invalid bubble produced bounds %+v", got)
	}
}

func TestCellTextureScale(t *testing.T) {
	if got := cellTextureScale(492, 752); got != 1 {
		t.Errorf("100%% panel scale = %v, want 1", got)
	}
	if got := cellTextureScale(615, 940); got != 0.5 {
		t.Errorf("125%% panel scale = %v, want 0.5", got)
	}
	if got := cellTextureScale(4000, 3000); got > 0.25 {
		t.Errorf("huge bounds scale = %v, want <= 0.25", got)
	}
	if got := cellTextureScale(0, 0); got != 1 {
		t.Errorf("degenerate scale = %v, want 1", got)
	}
	if got := cellTextureScale(615, 940); float64(615*940)*got*got > cellTextureBudgetPx {
		t.Errorf("125%% render budget exceeded at scale %v", got)
	}
}

func TestCellEasingEndpoints(t *testing.T) {
	for name, fn := range map[string]func(float64) float64{
		"outCubic": cellEaseOutCubic,
		"inOut":    cellEaseInOut,
		"smooth":   cellSmoothstep,
	} {
		if got := fn(0); got != 0 {
			t.Errorf("%s(0) = %v, want 0", name, got)
		}
		if got := fn(1); got != 1 {
			t.Errorf("%s(1) = %v, want 1", name, got)
		}
		for _, v := range []float64{-1, 0.5, 2} {
			got := fn(v)
			if got < 0 || got > 1 {
				t.Errorf("%s(%v) = %v out of range", name, v, got)
			}
		}
	}
	if got := cellWobble(0); got != 0 {
		t.Errorf("wobble(0) = %v", got)
	}
	if got := cellWobble(1); got != 0 {
		t.Errorf("wobble(1) = %v", got)
	}
}

func TestCellFrameClampsTime(t *testing.T) {
	spec := testCellSpec(cellSplit)
	start := cellFrameAt(spec, -1)
	zero := cellFrameAt(spec, 0)
	if start.Blob != zero.Blob || start.Circle != zero.Circle {
		t.Error("-1 did not clamp to the start")
	}
	end := cellFrameAt(spec, 2)
	final := cellFrameAt(spec, 1)
	if end.Blob != final.Blob || end.BlobAlpha != final.BlobAlpha {
		t.Error("2 did not clamp to the end")
	}
}

func TestCellGeometryOnNegativeOriginMonitor(t *testing.T) {
	// A right-hand monitor whose work area starts at X=-2560, with the bubble
	// snapped to that monitor's right half: the panel extends to its left, so
	// the bulge points negative and the bounds carry the negative origin.
	spec := cellSpec{
		Direction: cellSplit,
		Bubble:    rect{X: -460, Y: 300, W: 60, H: 60},
		Panel:     rect{X: -860, Y: 106, W: 460, H: 720},
		DPI:       120,
	}
	start := cellFrameAt(spec, 0)
	if start.Blob.X >= start.Circle.X {
		t.Errorf("bulge x = %v, want left of the circle %v", start.Blob.X, start.Circle.X)
	}
	end := cellFrameAt(spec, 1)
	wantX := float64(spec.Panel.X) + float64(spec.Panel.W)/2
	if end.Blob.X != wantX {
		t.Errorf("final blob x = %v, want the panel centre %v", end.Blob.X, wantX)
	}
	bounds := cellBoundsFor(spec.Bubble, spec.Panel, spec.DPI)
	if bounds.X >= spec.Panel.X {
		t.Errorf("bounds x = %d did not extend past the negative panel origin", bounds.X)
	}
}

func TestCellSplitStartsAsTheBubble(t *testing.T) {
	spec := testCellSpec(cellSplit)
	frame := cellFrameAt(spec, 0)
	wantR := 60 * bubbleRadiusFactor * 0.98
	if !near(frame.Circle.R, wantR, 1e-9) {
		t.Errorf("circle radius = %v, want %v", frame.Circle.R, wantR)
	}
	if frame.CircleAlpha != 1 || frame.BlobAlpha != 1 {
		t.Errorf("start alphas = %v/%v, want 1/1", frame.CircleAlpha, frame.BlobAlpha)
	}
	if frame.K <= 0 {
		t.Error("start must be a smooth union, not a hard one")
	}
	if !cellCoveredAt(frame, frame.Circle.X, frame.Circle.Y) {
		t.Error("the bubble centre is not water at t=0")
	}
}

func TestCellSplitEndsOnThePanelRect(t *testing.T) {
	spec := testCellSpec(cellSplit)
	frame := cellFrameAt(spec, 1)
	if frame.BlobAlpha != 0 || frame.CircleAlpha != 0 {
		t.Errorf("final alphas = %v/%v, want 0/0 (the panel is revealed)", frame.BlobAlpha, frame.CircleAlpha)
	}
	if frame.K != 0 {
		t.Errorf("final k = %v, want 0", frame.K)
	}
	if frame.Blob.X != float64(spec.Panel.X)+float64(spec.Panel.W)/2 ||
		frame.Blob.W != float64(spec.Panel.W) ||
		frame.Blob.H != float64(spec.Panel.H) {
		t.Errorf("final blob = %+v, want the panel rect", frame.Blob)
	}
	wantR := float64(cellLogicalScale(spec.DPI, cellCornerLogical))
	if frame.Blob.R != wantR {
		t.Errorf("final corner radius = %v, want %v", frame.Blob.R, wantR)
	}
}

func TestCellSplitNecksAndPinches(t *testing.T) {
	spec := testCellSpec(cellSplit)
	widthAt := func(frame cellFrame, f float64) float64 {
		x := cellLerp(frame.Circle.X, frame.Blob.X, f)
		y := cellLerp(frame.Circle.Y, frame.Blob.Y, f)
		nx := -(frame.Blob.Y - frame.Circle.Y)
		ny := frame.Blob.X - frame.Circle.X
		n := math.Hypot(nx, ny)
		if n == 0 {
			return 0
		}
		nx, ny = nx/n, ny/n
		width := 0.0
		for step := -70.0; step <= 70.0; step += 0.25 {
			if cellCoveredAt(frame, x+nx*step, y+ny*step) {
				width += 0.25
			}
		}
		return width
	}

	// Before the pinch the shapes are one body with a narrow waist between the
	// disc and the bulb.
	neck := cellFrameAt(spec, 0.34)
	widths := make([]float64, 9)
	for i := range widths {
		widths[i] = widthAt(neck, 0.1+0.1*float64(i))
	}
	waist := math.MaxFloat64
	for _, w := range widths[1:8] {
		waist = math.Min(waist, w)
	}
	if waist <= 0 {
		t.Fatalf("neck body is broken at t=0.34: widths %.1f", widths)
	}
	if waist > 0.85*widths[0] || waist > 0.90*widths[8] {
		t.Errorf("no waist between the disc and the bulb: widths %.1f", widths)
	}

	// Just after the pinch the bridge is gone: a sample along the axis finds
	// a real gap between the disc and the detached blob.
	after := cellFrameAt(spec, cellOpenPinch+0.06)
	gap := 0.0
	for step := 0.0; step <= 1.0; step += 0.002 {
		x := cellLerp(after.Circle.X, after.Blob.X, step)
		y := cellLerp(after.Circle.Y, after.Blob.Y, step)
		if !cellCoveredAt(after, x, y) {
			gap++
		}
	}
	if gap < 0.02 {
		t.Errorf("no gap after the pinch (gap fraction %.3f)", gap)
	}
}

func TestCellSplitDrainsAndFades(t *testing.T) {
	spec := testCellSpec(cellSplit)
	beforePinch := cellFrameAt(spec, cellOpenPinch-0.01)
	afterPinch := cellFrameAt(spec, cellOpenPinch+0.20)
	if beforePinch.CircleAlpha != 1 {
		t.Errorf("circle alpha before pinch = %v, want 1", beforePinch.CircleAlpha)
	}
	if afterPinch.CircleAlpha != 0 {
		t.Errorf("circle alpha after the fade = %v, want 0", afterPinch.CircleAlpha)
	}
	reveal := cellFrameAt(spec, cellOpenReveal)
	if reveal.BlobAlpha <= 0.5 {
		t.Errorf("blob alpha at reveal = %v, want covered", reveal.BlobAlpha)
	}
	if end := cellFrameAt(spec, 1); end.BlobAlpha != 0 {
		t.Errorf("blob alpha at the end = %v, want 0", end.BlobAlpha)
	}
}

func TestCellMergeStartsOverThePanelAndReconnects(t *testing.T) {
	spec := testCellSpec(cellMerge)
	start := cellFrameAt(spec, 0)
	if start.BlobAlpha != 1 || start.CircleAlpha != 0 {
		t.Errorf("merge start alphas = %v/%v, want blob only", start.BlobAlpha, start.CircleAlpha)
	}
	if start.Blob.X != float64(spec.Panel.X)+float64(spec.Panel.W)/2 ||
		start.Blob.W != float64(spec.Panel.W) {
		t.Errorf("merge start blob = %+v, want the panel rect", start.Blob)
	}
	if start.K != 0 {
		t.Errorf("merge start k = %v, want 0 (detached)", start.K)
	}

	shrink := cellFrameAt(spec, cellCloseShrink)
	if shrink.K != 0 {
		t.Errorf("k during the shrink = %v, want 0", shrink.K)
	}
	merge := cellFrameAt(spec, cellCloseMerge)
	if merge.K <= 0 {
		t.Errorf("k at the merge = %v, want positive (reconnected)", merge.K)
	}
	if merge.CircleAlpha <= 0.2 {
		t.Errorf("circle alpha at the merge = %v, want the water back", merge.CircleAlpha)
	}
	end := cellFrameAt(spec, 1)
	if end.CircleAlpha != 0 || end.BlobAlpha != 0 {
		t.Errorf("merge end alphas = %v/%v, want the overlay gone", end.CircleAlpha, end.BlobAlpha)
	}
}

func TestCellAccentFollowsTheBubbleState(t *testing.T) {
	cases := []struct {
		state bubbleState
		want  rgba
	}{
		{bubbleReady, colIndigo},
		{bubbleWorking, accentLightFor(colIndigo)},
		{bubbleNeedsYou, colAmber},
		{bubbleControlling, colControl},
	}
	for _, tc := range cases {
		got := cellAccentFor(bubbleOptions{State: tc.state})
		if got.a != 1 {
			t.Errorf("state %d accent alpha = %v, want 1", tc.state, got.a)
		}
		if !near(got.r, tc.want.r, 1e-9) || !near(got.g, tc.want.g, 1e-9) || !near(got.b, tc.want.b, 1e-9) {
			t.Errorf("state %d accent = %+v, want %+v", tc.state, got, tc.want)
		}
	}
	// The shared theme accent replaces the ready ink; the state inks still win.
	coral := presetAccents["CORAL"]
	if got := cellAccentFor(bubbleOptions{State: bubbleReady, Accent: coral}); got != coral {
		t.Errorf("themed ready accent = %+v, want coral", got)
	}
	if got := cellAccentFor(bubbleOptions{State: bubbleNeedsYou, Accent: coral}); got != colAmber {
		t.Errorf("themed needs-you accent = %+v, want amber", got)
	}
}

// The droplet must travel from the bubble to the beside panel: the final blob
// sits on the panel rect and the first detached frame moved toward it.
func TestCellSplitTravelsToTheBesidePanel(t *testing.T) {
	spec := testCellSpec(cellSplit)
	if rectsOverlap(spec.Panel, spec.Bubble) {
		t.Fatalf("test geometry already overlaps: panel %+v bubble %+v", spec.Panel, spec.Bubble)
	}
	start := cellFrameAt(spec, 0)
	if start.Blob.X <= start.Circle.X {
		t.Errorf("bulge x = %v, want right of the circle %v", start.Blob.X, start.Circle.X)
	}
	end := cellFrameAt(spec, 1)
	wantX := float64(spec.Panel.X) + float64(spec.Panel.W)/2
	wantY := float64(spec.Panel.Y) + float64(spec.Panel.H)/2
	if end.Blob.X != wantX || end.Blob.Y != wantY {
		t.Errorf("final blob = (%v,%v), want the panel centre (%v,%v)", end.Blob.X, end.Blob.Y, wantX, wantY)
	}
}

func TestRenderCellTexture(t *testing.T) {
	spec := cellSpec{
		Direction: cellSplit,
		Bubble:    rect{X: 10, Y: 40, W: 60, H: 60},
		Panel:     rect{X: 10, Y: 10, W: 160, H: 120},
		DPI:       96,
	}
	bounds := cellBoundsFor(spec.Bubble, spec.Panel, spec.DPI)
	w, h := int(bounds.W), int(bounds.H)
	dst := make([]byte, w*h*4)
	var rast cellRaster
	accent := cellAccentFor(bubbleOptions{State: bubbleReady})

	rast.renderTexture(dst, bounds, cellFrameAt(spec, 0), accent)
	cx := int(float64(spec.Bubble.X+30) - float64(bounds.X))
	cy := int(float64(spec.Bubble.Y+30) - float64(bounds.Y))
	idx := (cy*w + cx) * 4
	if dst[idx+3] == 0 {
		t.Fatal("bubble centre is transparent at t=0")
	}
	if dst[idx+0] <= dst[idx+2] {
		t.Errorf("water is not blue-led: b=%d r=%d", dst[idx+0], dst[idx+2])
	}
	if dst[idx+3] < 200 {
		t.Errorf("water alpha = %d, want nearly opaque", dst[idx+3])
	}
	if dst[3] != 0 {
		t.Errorf("bounds corner alpha = %d, want 0", dst[3])
	}
	if dst[idx+0] > dst[idx+3] || dst[idx+2] > dst[idx+3] {
		t.Errorf("frame is not premultiplied: b=%d r=%d a=%d", dst[idx+0], dst[idx+2], dst[idx+3])
	}

	// Late in the opening the blob covers the panel's body.
	rast.renderTexture(dst, bounds, cellFrameAt(spec, 0.78), accent)
	px := int(float64(spec.Panel.X+80) - float64(bounds.X))
	py := int(float64(spec.Panel.Y+60) - float64(bounds.Y))
	idx = (py*w + px) * 4
	if dst[idx+3] < 180 {
		t.Errorf("panel body alpha at the reveal = %d, want the blob", dst[idx+3])
	}

	// The final overlay frame is empty: the panel itself is the content.
	clear(dst)
	rast.renderTexture(dst, bounds, cellFrameAt(spec, 1), accent)
	for i := 3; i < len(dst); i += 4 {
		if dst[i] != 0 {
			t.Fatalf("final frame alpha at pixel %d = %d, want 0", i/4, dst[i])
		}
	}
}

func TestRenderCellTextureDownscalesLargeBounds(t *testing.T) {
	spec := cellSpec{
		Direction: cellSplit,
		Bubble:    rect{X: 500, Y: 380, W: 75, H: 75},
		Panel:     rect{X: 500, Y: 131, W: 575, H: 900},
		DPI:       120,
	}
	bounds := cellBoundsFor(spec.Bubble, spec.Panel, spec.DPI)
	if scale := cellTextureScale(int(bounds.W), int(bounds.H)); scale != 0.5 {
		t.Fatalf("125%% scale = %v, want the downscaled path", scale)
	}
	dst := make([]byte, int(bounds.W)*int(bounds.H)*4)
	var rast cellRaster
	rast.renderTexture(dst, bounds, cellFrameAt(spec, 0.6), cellAccentFor(bubbleOptions{}))
	if cap(rast.low) == 0 {
		t.Fatal("the downscaled path did not use its scratch buffer")
	}
	if len(rast.low) >= len(dst) {
		t.Errorf("scratch = %d bytes, want less than the full frame (%d)", len(rast.low), len(dst))
	}
	// The upscale must still leave the shape opaque at the panel body.
	px := int(float64(spec.Panel.X+300) - float64(bounds.X))
	py := int(float64(spec.Panel.Y+450) - float64(bounds.Y))
	if a := dst[(py*int(bounds.W)+px)*4+3]; a < 180 {
		t.Errorf("upscaled body alpha = %d", a)
	}
}

func TestUpscaleCellPremulIsExactAtOneToOne(t *testing.T) {
	src := []byte{1, 2, 3, 4, 5, 6, 7, 8}
	dst := make([]byte, len(src))
	var rast cellRaster
	rast.upscale(dst, 2, 1, src, 2, 1)
	for i := range src {
		if dst[i] != src[i] {
			t.Fatalf("1:1 upscale changed byte %d: %d != %d", i, dst[i], src[i])
		}
	}
	// Downscaled frames must not darken: an opaque white 2x2 source stays 255.
	white := []byte{255, 255, 255, 255}
	big := make([]byte, 2*2*4)
	rast.upscale(big, 2, 2, white, 1, 1)
	for i := 0; i < len(big); i += 4 {
		if big[i] != 255 || big[i+3] != 255 {
			t.Fatalf("upscaled white byte %d = %d", i, big[i])
		}
	}
}

// TestCellDivisionPreview writes the reviewed frame strip when
// IDUPI_CELL_PREVIEW points at a directory: 12 opening frames and 12 closing
// frames over a dark background, with a faint panel outline so the blob's
// final rect can be judged.
func TestCellDivisionPreview(t *testing.T) {
	dir := os.Getenv("IDUPI_CELL_PREVIEW")
	if dir == "" {
		t.Skip("set IDUPI_CELL_PREVIEW to a directory to dump the cell-division strip")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	const frames = 12
	const cols = 6
	const gap = 8
	accent := cellAccentFor(bubbleOptions{State: bubbleReady})
	openSpec := testCellSpec(cellSplit)
	bounds := cellBoundsFor(openSpec.Bubble, openSpec.Panel, openSpec.DPI)
	tileW, tileH := int(bounds.W)/2, int(bounds.H)/2
	sheetW := cols*tileW + (cols+1)*gap
	rows := 2 * frames / cols
	sheetH := rows*tileH + (rows+1)*gap
	sheet := image.NewNRGBA(image.Rect(0, 0, sheetW, sheetH))
	bg := color.NRGBA{R: 0x0B, G: 0x11, B: 0x20, A: 255}
	for y := 0; y < sheetH; y++ {
		for x := 0; x < sheetW; x++ {
			sheet.SetNRGBA(x, y, bg)
		}
	}

	var rast cellRaster
	frameBuf := make([]byte, int(bounds.W)*int(bounds.H)*4)
	for i := 0; i < 2*frames; i++ {
		dir := cellSplit
		progress := float64(i%frames) / float64(frames-1)
		if i >= frames {
			dir = cellMerge
		}
		spec := testCellSpec(dir)
		rast.renderTexture(frameBuf, bounds, cellFrameAt(spec, progress), accent)
		tile := previewTile(frameBuf, bounds, bg)
		outline := color.NRGBA{R: 0x8A, G: 0x96, B: 0xB8, A: 70}
		drawPreviewPanelOutline(tile, bounds, spec.Panel, outline)
		col := i % cols
		row := i / cols
		x0 := gap + col*(tileW+gap)
		y0 := gap + row*(tileH+gap)
		for y := 0; y < tileH; y++ {
			for x := 0; x < tileW; x++ {
				sheet.SetNRGBA(x0+x, y0+y, tile.NRGBAAt(x, y))
			}
		}
	}
	path := filepath.Join(dir, "cell-division-sheet.png")
	writeNRGBA(t, path, sheet)
	t.Logf("wrote %s", path)
}

// previewTile composites the premultiplied frame over the dark sheet colour
// and box-filters it to half size.
func previewTile(bgra []byte, bounds rect, bg color.NRGBA) *image.NRGBA {
	w, h := int(bounds.W), int(bounds.H)
	full := image.NewNRGBA(image.Rect(0, 0, w, h))
	for y := 0; y < h; y++ {
		for x := 0; x < w; x++ {
			i := (y*w + x) * 4
			a := float64(bgra[i+3]) / 255
			full.SetNRGBA(x, y, color.NRGBA{
				R: uint8(math.Round(float64(bgra[i+2]) + float64(bg.R)*(1-a))),
				G: uint8(math.Round(float64(bgra[i+1]) + float64(bg.G)*(1-a))),
				B: uint8(math.Round(float64(bgra[i+0]) + float64(bg.B)*(1-a))),
				A: 255,
			})
		}
	}
	tw, th := w/2, h/2
	tile := image.NewNRGBA(image.Rect(0, 0, tw, th))
	for y := 0; y < th; y++ {
		for x := 0; x < tw; x++ {
			var r, g, b int
			for dy := 0; dy < 2; dy++ {
				for dx := 0; dx < 2; dx++ {
					c := full.NRGBAAt(2*x+dx, 2*y+dy)
					r += int(c.R)
					g += int(c.G)
					b += int(c.B)
				}
			}
			tile.SetNRGBA(x, y, color.NRGBA{R: uint8(r / 4), G: uint8(g / 4), B: uint8(b / 4), A: 255})
		}
	}
	return tile
}

// drawPreviewPanelOutline marks the panel's target rect so the reviewer can
// see whether the blob really lands on it.
func drawPreviewPanelOutline(tile *image.NRGBA, bounds, panel rect, ink color.NRGBA) {
	x0 := (int(panel.X-bounds.X) + 1) / 2
	y0 := (int(panel.Y-bounds.Y) + 1) / 2
	x1 := (int(panel.X-bounds.X) + int(panel.W)) / 2
	y1 := (int(panel.Y-bounds.Y) + int(panel.H)) / 2
	b := tile.Bounds()
	set := func(x, y int) {
		if x < b.Min.X || y < b.Min.Y || x >= b.Max.X || y >= b.Max.Y {
			return
		}
		base := tile.NRGBAAt(x, y)
		tile.SetNRGBA(x, y, color.NRGBA{
			R: blendByte(base.R, ink.R, ink.A),
			G: blendByte(base.G, ink.G, ink.A),
			B: blendByte(base.B, ink.B, ink.A),
			A: 255,
		})
	}
	for x := x0; x <= x1; x++ {
		set(x, y0)
		set(x, y1)
	}
	for y := y0; y <= y1; y++ {
		set(x0, y)
		set(x1, y)
	}
}

func blendByte(dst, src byte, alpha uint8) uint8 {
	a := float64(alpha) / 255
	return uint8(math.Round(float64(src)*a + float64(dst)*(1-a)))
}

// TestCellDivisionFrameBudget checks the pixel budget the live runner relies
// on; the wall-clock cost is covered by BenchmarkRenderCellTexture.
func TestCellDivisionFrameBudget(t *testing.T) {
	spec := cellSpec{
		Direction: cellSplit,
		Bubble:    rect{X: 500, Y: 380, W: 75, H: 75},
		Panel:     rect{X: 500, Y: 131, W: 575, H: 900},
		DPI:       120,
	}
	bounds := cellBoundsFor(spec.Bubble, spec.Panel, spec.DPI)
	scale := cellTextureScale(int(bounds.W), int(bounds.H))
	rendered := float64(bounds.W) * float64(bounds.H) * scale * scale
	if rendered > cellTextureBudgetPx {
		t.Fatalf("125%% frame rasterises %0.f px, budget %d", rendered, cellTextureBudgetPx)
	}
}

func BenchmarkRenderCellTexture(b *testing.B) {
	cases := []struct {
		name  string
		spec  cellSpec
		dpi   uint32
		frame float64
	}{
		{
			name:  "125pct-auto",
			spec:  cellSpec{Direction: cellSplit, Bubble: rect{X: 500, Y: 380, W: 75, H: 75}, Panel: rect{X: 500, Y: 131, W: 575, H: 900}, DPI: 120},
			frame: 0.60,
		},
		{
			name:  "100pct-auto",
			spec:  cellSpec{Direction: cellSplit, Bubble: rect{X: 400, Y: 300, W: 60, H: 60}, Panel: rect{X: 400, Y: 106, W: 460, H: 720}, DPI: 96},
			frame: 0.60,
		},
	}
	accent := cellAccentFor(bubbleOptions{State: bubbleReady})
	for _, tc := range cases {
		b.Run(tc.name, func(b *testing.B) {
			bounds := cellBoundsFor(tc.spec.Bubble, tc.spec.Panel, tc.spec.DPI)
			dst := make([]byte, int(bounds.W)*int(bounds.H)*4)
			frame := cellFrameAt(tc.spec, tc.frame)
			var rast cellRaster
			b.SetBytes(int64(len(dst)))
			b.ResetTimer()
			for i := 0; i < b.N; i++ {
				rast.renderTexture(dst, bounds, frame, accent)
			}
		})
	}
}
