package main

import "math"

// Cell division: the liquid split between the bubble and the anchored panel.
//
// The water is a metaball: a circle staying in the bubble and a rounded rect
// growing out of it. Both are signed distance fields (SDFs), joined with a
// smooth minimum whose radius k shrinks over the opening's first half until
// the neck pinches off; the detached blob then expands into the panel's exact
// rounded rect while the panel window appears underneath and the blob fades.
// Closing reverses the path: the blob starts over the panel, shrinks back to a
// neck, reconnects and merges while the bubble level rises.
//
// The type owns no window and no clock: cellFrameAt is a pure function of the
// normalized time, so the timeline, easing, pinch and neck geometry are
// exercised by unit tests without a screen. The Windows overlay lives in
// celldivision_windows.go; the rasterer here is pure Go and previewable
// without a display (IDUPI_CELL_PREVIEW).
const (
	// Transition lengths and the frame cadence (16 ms ≈ 60 fps, above the
	// 50 fps floor the owner asked for).
	cellOpenMillis  = 380
	cellCloseMillis = 320
	cellTickMillis  = 16

	// Phase landmarks as fractions of the transition. After the pinch the
	// detached droplet travels to the panel centre as a round blob before it
	// inflates into the panel's rounded rect; inflating from the pinch point
	// would swallow the bubble and erase the split reading.
	cellOpenPinch       = 0.40 // the neck separates and the bubble drains
	cellOpenTravelEnd   = 0.56 // the droplet has reached the panel centre
	cellOpenReveal      = 0.86 // the panel appears under the expanded blob
	cellOpenCircleFade  = 0.14 // circle alpha fade span, after the pinch
	cellOpenBlobFade    = 0.88 // the blob starts fading once the panel is up
	cellCloseShrink     = 0.44 // panel blob -> detached droplet at the centre
	cellCloseTravelEnd  = 0.60 // droplet -> detached neck bulb
	cellCloseMerge      = 0.74 // the neck reconnects and the bubble absorbs
	cellCloseMergeEnd   = 0.84 // the bulb has landed back inside the circle
	cellCloseBlobFade   = 0.86 // the overlay fades over the merged bubble
	cellCornerLogical   = 8    // Win11 panel corner radius, logical px
	cellBoundsMargin    = 16   // logical px of slack for the wobble and AA
	cellTextureBudgetPx = 420_000
)

// cellDirection is the way the water moves.
type cellDirection int

const (
	cellSplit cellDirection = iota // bubble -> panel (open)
	cellMerge                      // panel -> bubble (close)
)

// cellSpec is the frozen geometry of one transition.
type cellSpec struct {
	Direction cellDirection
	Bubble    rect // bubble window rect (square)
	Panel     rect // panel window rect: the blob's final/source rounded rect
	DPI       uint32
}

// cellCircle is the water disc that stays in the bubble.
type cellCircle struct {
	X, Y, R float64
}

// cellBlob is the travelling rounded rect, centre-based.
type cellBlob struct {
	X, Y, W, H, R float64
}

// cellFrame is the liquid at one normalized moment. CircleAlpha and BlobAlpha
// are independent because the bubble's disc fades out after the pinch while
// the detached blob is already opaque. K is the smooth-union radius in screen
// pixels; zero is a hard union (used once the neck has pinched off).
type cellFrame struct {
	Circle      cellCircle
	Blob        cellBlob
	K           float64
	CircleAlpha float64
	BlobAlpha   float64
}

// cellTimeline is the clock the runner needs, with the one-shot side effects
// it must fire: drain at the pinch, reveal at the panel moment, absorb at the
// merge. A landmark of -1 means the direction does not use it.
type cellTimeline struct {
	Duration float64 // seconds
	Pinch    float64
	Reveal   float64
	Merge    float64
}

func cellTimelineFor(dir cellDirection) cellTimeline {
	if dir == cellSplit {
		return cellTimeline{
			Duration: float64(cellOpenMillis) / 1000,
			Pinch:    cellOpenPinch,
			Reveal:   cellOpenReveal,
			Merge:    -1,
		}
	}
	return cellTimeline{
		Duration: float64(cellCloseMillis) / 1000,
		Pinch:    -1,
		Reveal:   -1,
		Merge:    cellCloseMerge,
	}
}

// cellAnimationAllowed is the reduced-motion and failure gate: the owner's
// Windows animation preference must be on and the overlay must exist. Any
// failure falls back to the instant show/hide.
func cellAnimationAllowed(clientAreaAnimations, overlayReady bool) bool {
	return clientAreaAnimations && overlayReady
}

// cellBoundsFor is the overlay window: the union of the bubble and panel rects
// on the bubble's monitor (absolute screen pixels, negative origins included)
// plus slack for the smooth-min bulge and the elastic wobble.
func cellBoundsFor(bubble, panel rect, dpi uint32) rect {
	if !bubble.valid() || !panel.valid() {
		return rect{}
	}
	left := bubble.X
	if panel.X < left {
		left = panel.X
	}
	top := bubble.Y
	if panel.Y < top {
		top = panel.Y
	}
	right := bubble.X + bubble.W
	if panel.X+panel.W > right {
		right = panel.X + panel.W
	}
	bottom := bubble.Y + bubble.H
	if panel.Y+panel.H > bottom {
		bottom = panel.Y + panel.H
	}
	margin := cellLogicalScale(dpi, cellBoundsMargin)
	return rect{X: left - margin, Y: top - margin, W: right - left + 2*margin, H: bottom - top + 2*margin}
}

// cellTextureScale picks the raster resolution for a bounding box. The blob is
// soft, so rendering the whole panel rect at half resolution and upscaling is
// visually indistinguishable while keeping the frame well under the 8 ms
// budget at 125% DPI (the benchmark covers this).
func cellTextureScale(w, h int) float64 {
	if w <= 0 || h <= 0 {
		return 1
	}
	n := float64(w) * float64(h)
	for _, scale := range []float64{1, 0.5, 1.0 / 3, 0.25, 0.2, 0.125} {
		if n*scale*scale <= cellTextureBudgetPx {
			return scale
		}
	}
	return 0.125
}

// cellLogicalScale mirrors scaleFor for the pure model, which must stay free
// of Win32 imports.
func cellLogicalScale(dpi uint32, logical int32) int32 {
	if dpi == 0 {
		dpi = 96
	}
	return int32(float64(logical)*float64(dpi)/96.0 + 0.5)
}

// cellAccentFor follows the bubble's current state ink, forced opaque: the
// water is the state colour (indigo when calm, light indigo working, amber
// needs-you, sky blue controlling, muted unavailable).
func cellAccentFor(opts bubbleOptions) rgba {
	c := ringColorFor(opts)
	c.a = 1
	return c
}

// cellGeometry is the shared skeleton of both directions.
type cellGeometry struct {
	cx, cy     float64
	r          float64
	dirX, dirY float64

	panelCx, panelCy float64
	panelW, panelH   float64
	panelR           float64

	bulbR     float64
	seedR     float64
	k0        float64
	startD    float64
	pinchD    float64
	startBlob cellBlob
	pinchBlob cellBlob
	panelBlob cellBlob
	panelDrop cellBlob
}

func cellGeometryFor(spec cellSpec) cellGeometry {
	size := float64(spec.Bubble.W)
	r := size * bubbleRadiusFactor * 0.98
	cx := float64(spec.Bubble.X) + size/2
	cy := float64(spec.Bubble.Y) + size/2
	pcx := float64(spec.Panel.X) + float64(spec.Panel.W)/2
	pcy := float64(spec.Panel.Y) + float64(spec.Panel.H)/2

	dx, dy := pcx-cx, pcy-cy
	dist := math.Hypot(dx, dy)
	if dist < 0.001 {
		dx, dy, dist = 1, 0, 1
	}
	dirX, dirY := dx/dist, dy/dist

	bulbR := r * cellBulbRadiusFactor
	seedR := r * cellSeedRadiusFactor
	panelR := float64(cellLogicalScale(spec.DPI, cellCornerLogical))
	if maxR := math.Min(float64(spec.Panel.W), float64(spec.Panel.H)) / 2; panelR > maxR {
		panelR = maxR
	}

	g := cellGeometry{
		cx: cx, cy: cy, r: r,
		dirX: dirX, dirY: dirY,
		panelCx: pcx, panelCy: pcy,
		panelW: float64(spec.Panel.W), panelH: float64(spec.Panel.H),
		panelR: panelR,
		bulbR:  bulbR,
		seedR:  seedR,
		k0:     r * cellUnionKFactor,
		startD: r * cellStartOffsetFactor,
		pinchD: r + bulbR + math.Max(1.6, size*cellPinchGapFactor),
	}
	g.startBlob = cellBlob{X: cx + dirX*g.startD, Y: cy + dirY*g.startD, W: 2 * seedR, H: 2 * seedR, R: seedR}
	g.pinchBlob = cellBlob{X: cx + dirX*g.pinchD, Y: cy + dirY*g.pinchD, W: 2 * bulbR, H: 2 * bulbR, R: bulbR}
	g.panelBlob = cellBlob{X: pcx, Y: pcy, W: g.panelW, H: g.panelH, R: panelR}
	g.panelDrop = cellBlob{X: pcx, Y: pcy, W: 2 * bulbR, H: 2 * bulbR, R: bulbR}
	return g
}

// Bulge tuning: how big the seed, the detached bulb and the smooth-union
// bridge are, relative to the water disc radius. The bulb stays clearly
// smaller than the disc so the metaball forms a waist instead of a peanut.
const (
	cellBulbRadiusFactor  = 0.62
	cellSeedRadiusFactor  = 0.35
	cellUnionKFactor      = 0.90
	cellStartOffsetFactor = 0.40
	cellPinchGapFactor    = 0.028
)

// cellFrameAt is the pure heart: what the water looks like at t ∈ [0,1].
func cellFrameAt(spec cellSpec, t float64) cellFrame {
	if !spec.Bubble.valid() || !spec.Panel.valid() {
		return cellFrame{}
	}
	g := cellGeometryFor(spec)
	t = clamp01(t)
	if spec.Direction == cellSplit {
		return cellSplitFrame(g, t)
	}
	return cellMergeFrame(g, t)
}

func cellSplitFrame(g cellGeometry, t float64) cellFrame {
	// Phase 1: the bubble bulges. The bulb grows out of the disc while the
	// smooth-union radius shrinks quadratically, so the bridge thins late and
	// reads as a neck instead of the two circles simply drifting apart.
	p := clamp01(t / cellOpenPinch)
	ease := cellEaseOutCubic(p)
	bulbR := cellLerp(g.seedR, g.bulbR, ease)
	dist := cellLerp(g.startD, g.pinchD, ease)
	bulb := cellBlob{
		X: g.cx + g.dirX*dist,
		Y: g.cy + g.dirY*dist,
		W: 2 * bulbR,
		H: 2 * bulbR,
		R: bulbR,
	}
	frame := cellFrame{
		Circle:      cellCircle{X: g.cx, Y: g.cy, R: g.r},
		Blob:        bulb,
		K:           g.k0 * (1 - p*p),
		CircleAlpha: 1,
		BlobAlpha:   1,
	}

	// Phase 2: the detached droplet flies to the panel centre as a round blob
	// (it must NOT inflate where the pinch happened, or it would immediately
	// swallow the bubble and erase the split), then blooms into the panel's
	// exact rounded rect. The bloom lands exactly on the reveal, so the panel
	// window appears under a blob that already covers it. The circle fades
	// quickly so the bubble behind shows its draining water.
	if t > cellOpenPinch {
		blob := g.pinchBlob
		switch {
		case t < cellOpenTravelEnd:
			e := cellEaseOutCubic((t - cellOpenPinch) / (cellOpenTravelEnd - cellOpenPinch))
			blob = cellLerpBlob(g.pinchBlob, g.panelDrop, e)
		case t < cellOpenReveal:
			e := cellEaseOutCubic((t - cellOpenTravelEnd) / (cellOpenReveal - cellOpenTravelEnd))
			blob = cellLerpBlob(g.panelDrop, g.panelBlob, e)
			blob.R = cellLerp(g.bulbR, g.panelR, e)
		default:
			blob = g.panelBlob
		}
		wob := cellWobble(clamp01((t - cellOpenPinch) / (cellOpenReveal - cellOpenPinch)))
		blob.X += (-g.dirY) * wob * cellWobbleOffset
		blob.Y += g.dirX * wob * cellWobbleOffset
		blob.W *= 1 + cellWobbleScale*wob
		blob.H *= 1 + cellWobbleScale*wob
		frame.K = 0
		frame.Blob = blob
		frame.CircleAlpha = 1 - cellSmoothstep(clamp01((t-cellOpenPinch)/cellOpenCircleFade))
	}
	frame.BlobAlpha = 1 - cellSmoothstep(cellProgress(t, cellOpenBlobFade, 1))
	return frame
}

func cellMergeFrame(g cellGeometry, t float64) cellFrame {
	circle := cellCircle{X: g.cx, Y: g.cy, R: g.r}
	var frame cellFrame
	wob := 0.0
	switch {
	case t < cellCloseShrink:
		// The panel blob shrinks and rounds into the droplet at its centre,
		// mirroring the opening's bloom.
		p := cellEaseInOut(t / cellCloseShrink)
		frame.Blob = cellLerpBlob(g.panelBlob, g.panelDrop, p)
		frame.Blob.R = cellLerp(g.panelR, g.bulbR, p)
		frame.BlobAlpha = 1
	case t < cellCloseTravelEnd:
		// The droplet travels back to the pinch point, still detached.
		p := cellEaseInOut((t - cellCloseShrink) / (cellCloseTravelEnd - cellCloseShrink))
		frame.Blob = cellLerpBlob(g.panelDrop, g.pinchBlob, p)
		frame.BlobAlpha = 1
		wob = cellWobble(p)
	default:
		// The bulb lands back into the disc while the smooth-union radius
		// grows: the neck reconnects and the water merges.
		q := clamp01((t - cellCloseTravelEnd) / (cellCloseMergeEnd - cellCloseTravelEnd))
		e := cellEaseInOut(q)
		frame.Blob = cellLerpBlob(g.pinchBlob, g.startBlob, e)
		frame.K = g.k0 * e
		frame.CircleAlpha = e
		frame.BlobAlpha = 1
		wob = cellWobble(q)
	}
	frame.Blob.X += (-g.dirY) * wob * cellWobbleOffset
	frame.Blob.Y += g.dirX * wob * cellWobbleOffset
	frame.Blob.W *= 1 + cellWobbleScale*wob
	frame.Blob.H *= 1 + cellWobbleScale*wob
	fade := 1 - cellSmoothstep(cellProgress(t, cellCloseBlobFade, 1))
	frame.Circle = circle
	frame.CircleAlpha *= fade
	frame.BlobAlpha *= fade
	return frame
}

// Wobble tuning: small enough to stay inside cellBoundsMargin, large enough
// to see the elastic recoil after the pinch.
const (
	cellWobbleScale  = 0.030
	cellWobbleOffset = 3.0
)

// cellWobble is a damped sine that starts at zero after the pinch, oscillates
// a couple of times and lands exactly on zero.
func cellWobble(q float64) float64 {
	if q <= 0 || q >= 1 {
		return 0
	}
	return math.Exp(-4.5*q) * math.Sin(2*math.Pi*1.7*q) * (1 - q)
}

// cellEaseOutCubic decelerates into the target: the blob leaves the bubble
// quickly and settles into the panel.
func cellEaseOutCubic(t float64) float64 {
	t = clamp01(t)
	p := 1 - t
	return 1 - p*p*p
}

// cellEaseInOut is the symmetric smooth curve used by the close reversal.
func cellEaseInOut(t float64) float64 {
	t = clamp01(t)
	return t * t * (3 - 2*t)
}

func cellSmoothstep(t float64) float64 {
	t = clamp01(t)
	return t * t * (3 - 2*t)
}

func cellProgress(t, start, end float64) float64 {
	if end <= start {
		if t >= end {
			return 1
		}
		return 0
	}
	return clamp01((t - start) / (end - start))
}

func cellLerp(a, b, t float64) float64 { return a + (b-a)*t }

func cellLerpBlob(a, b cellBlob, t float64) cellBlob {
	return cellBlob{
		X: cellLerp(a.X, b.X, t),
		Y: cellLerp(a.Y, b.Y, t),
		W: cellLerp(a.W, b.W, t),
		H: cellLerp(a.H, b.H, t),
		R: cellLerp(a.R, b.R, t),
	}
}

// cellSmoothMin is the polynomial smooth minimum behind the metaball neck.
func cellSmoothMin(a, b, k float64) float64 {
	if k <= 0 {
		return math.Min(a, b)
	}
	h := clamp01(0.5 + 0.5*(b-a)/k)
	return b + (a-b)*h - k*h*(1-h)
}

// cellRoundRectDistance is the exact signed distance to a rounded rectangle.
func cellRoundRectDistance(px, py float64, b cellBlob) float64 {
	hw, hh := b.W/2, b.H/2
	r := b.R
	if r > hw {
		r = hw
	}
	if r > hh {
		r = hh
	}
	if r < 0 {
		r = 0
	}
	qx := math.Abs(px-b.X) - (hw - r)
	qy := math.Abs(py-b.Y) - (hh - r)
	ax, ay := math.Max(qx, 0), math.Max(qy, 0)
	return math.Sqrt(ax*ax+ay*ay) + math.Min(math.Max(qx, qy), 0) - r
}

// cellCoveredAt is the union field test used by the tests: a point is liquid
// when it is inside the smooth-union silhouette and at least one shape is
// opaque there.
func cellCoveredAt(frame cellFrame, x, y float64) bool {
	dC := math.Hypot(x-frame.Circle.X, y-frame.Circle.Y) - frame.Circle.R
	dB := cellRoundRectDistance(x, y, frame.Blob)
	var d float64
	switch {
	case frame.K > 0:
		d = cellSmoothMin(dC, dB, frame.K)
	default:
		d = math.Min(dC, dB)
	}
	if d > 0 {
		return false
	}
	return frame.CircleAlpha > 0.5 || frame.BlobAlpha > 0.5
}

// --- raster -----------------------------------------------------------------

// cellMaterial is the water's glass look: a vertical gradient, a bright rim
// and a soft dome, all derived from the state accent like the bubble.
type cellMaterial struct {
	top, deep rgba
	rim       rgba
	rimPx     float64
	shadePx   float64
}

func newCellMaterial(accent rgba, frame cellFrame) cellMaterial {
	a := withAlpha(accent, 1)
	return cellMaterial{
		top:     withAlpha(mix(a, colPureWhite, 0.22), 0.94),
		deep:    withAlpha(mix(a, colObsidianBottom, 0.32), 0.94),
		rim:     withAlpha(mix(colPureWhite, a, 0.30), 0.62),
		rimPx:   math.Max(1.4, frame.Circle.R*0.07),
		shadePx: math.Max(10, frame.Circle.R*0.75),
	}
}

// cellRaster owns the reusable scratch buffers for the downscaled pass.
type cellRaster struct {
	low  []byte
	temp []byte // horizontal upscale pass
	rows []premulColor
	xs   []float64
	ys   []float64
}

// renderTexture rasterises one frame into dst as premultiplied BGRA of
// bounds.W × bounds.H pixels. Large bounds are rendered at a reduced scale and
// bilinearly upscaled, which keeps the per-frame cost inside the budget.
func (r *cellRaster) renderTexture(dst []byte, bounds rect, frame cellFrame, accent rgba) {
	if dst == nil || bounds.W <= 0 || bounds.H <= 0 {
		return
	}
	w, h := int(bounds.W), int(bounds.H)
	if len(dst) < w*h*4 {
		return
	}
	scale := cellTextureScale(w, h)
	if scale >= 0.999 {
		r.renderLow(dst, w, h, bounds, frame, accent)
		return
	}
	lowW := int(math.Round(float64(w)*scale + 0.5))
	lowH := int(math.Round(float64(h)*scale + 0.5))
	if lowW < 1 {
		lowW = 1
	}
	if lowH < 1 {
		lowH = 1
	}
	need := lowW * lowH * 4
	if cap(r.low) < need {
		r.low = make([]byte, need)
	}
	low := r.low[:need]
	r.renderLow(low, lowW, lowH, bounds, frame, accent)
	r.upscale(dst, w, h, low, lowW, lowH)
}

// renderLow rasterises the soft body. Only the shape's bounding box does real
// work; pixels far from both SDFs are written as transparent zeros.
func (r *cellRaster) renderLow(dst []byte, w, h int, bounds rect, frame cellFrame, accent rgba) {
	// The frame may be smaller than the previous one (the blob fades and the
	// close shrinks it), so every pixel that is not repainted must be zeroed;
	// otherwise stale water from the previous frame stays visible.
	clear(dst[:w*h*4])
	if len(r.rows) < h {
		r.rows = make([]premulColor, h)
	}
	if len(r.xs) < w {
		r.xs = make([]float64, w)
	}
	if len(r.ys) < h {
		r.ys = make([]float64, h)
	}
	sx := float64(bounds.W) / float64(w)
	sy := float64(bounds.H) / float64(h)
	pxAA := math.Max(sx, sy)
	mat := newCellMaterial(accent, frame)
	rimColor := premul(mat.rim)
	topColor := premul(mat.top)
	deepColor := premul(mat.deep)
	for y := 0; y < h; y++ {
		t := (float64(y) + 0.5) / float64(h)
		r.rows[y] = premulColor{
			r: topColor.r + (deepColor.r-topColor.r)*float32(t),
			g: topColor.g + (deepColor.g-topColor.g)*float32(t),
			b: topColor.b + (deepColor.b-topColor.b)*float32(t),
			a: topColor.a + (deepColor.a-topColor.a)*float32(t),
		}
		r.ys[y] = float64(bounds.Y) + (float64(y)+0.5)*sy
	}
	for x := 0; x < w; x++ {
		r.xs[x] = float64(bounds.X) + (float64(x)+0.5)*sx
	}

	circle := frame.Circle
	blob := frame.Blob
	circleReach := circle.R + frame.K + pxAA*2
	blobReachX := blob.W/2 + frame.K + pxAA*2
	blobReachY := blob.H/2 + frame.K + pxAA*2
	shadePx := mat.shadePx

	for y := 0; y < h; y++ {
		py := r.ys[y]
		row := r.rows[y]
		base := y * w * 4
		for x := 0; x < w; x++ {
			i := base + x*4
			px := r.xs[x]

			dC := math.Inf(1)
			if frame.CircleAlpha > 0 && math.Abs(px-circle.X) <= circleReach && math.Abs(py-circle.Y) <= circleReach {
				dxc, dyc := px-circle.X, py-circle.Y
				dC = math.Sqrt(dxc*dxc+dyc*dyc) - circle.R
			}
			dB := math.Inf(1)
			if frame.BlobAlpha > 0 && math.Abs(px-blob.X) <= blobReachX && math.Abs(py-blob.Y) <= blobReachY {
				dB = cellRoundRectDistance(px, py, blob)
			}
			if math.IsInf(dC, 1) && math.IsInf(dB, 1) {
				continue
			}
			var d float64
			switch {
			case math.IsInf(dC, 1):
				d = dB
			case math.IsInf(dB, 1):
				d = dC
			case frame.K > 0:
				d = cellSmoothMin(dC, dB, frame.K)
			default:
				d = math.Min(dC, dB)
			}
			cov := clamp01(0.5 - d/pxAA)
			if cov <= 0.002 {
				continue
			}
			var alpha float64
			if frame.K > 0 {
				// A smooth-union bridge belongs to neither SDF but is liquid:
				// it must be painted, or the neck renders as two loose discs.
				alpha = math.Max(frame.CircleAlpha, frame.BlobAlpha)
			} else {
				if dC <= 0.5 {
					alpha = math.Max(alpha, frame.CircleAlpha)
				}
				if dB <= 0.5 {
					alpha = math.Max(alpha, frame.BlobAlpha)
				}
			}
			if alpha <= 0 {
				continue
			}
			cov *= alpha

			r0 := float64(row.r)
			g0 := float64(row.g)
			b0 := float64(row.b)
			a0 := float64(row.a)

			// Soft inner gradient: darker towards the silhouette edge, like
			// the bubble's water body.
			edge := 1 - clamp01(-d/shadePx)
			shade := 1 - 0.16*edge
			r0 *= shade
			g0 *= shade
			b0 *= shade

			// Glass rim: the band just inside the edge, expressed as a
			// fraction of the shape's own coverage so the AA edge does not
			// get a double alpha ramp.
			covFull := clamp01(0.5 - d/pxAA)
			innerFull := clamp01(0.5 - (d+mat.rimPx)/pxAA)
			rim := 0.0
			if covFull > 0 {
				rim = clamp01((covFull - innerFull) / covFull)
			}
			if rim > 0 {
				r0 = r0*(1-rim) + float64(rimColor.r)*rim
				g0 = g0*(1-rim) + float64(rimColor.g)*rim
				b0 = b0*(1-rim) + float64(rimColor.b)*rim
				a0 = a0*(1-rim) + float64(rimColor.a)*rim
			}

			// Dome specular, anchored to the water disc; it fades with the
			// circle so the expanding blob keeps a liquid-lit side.
			if frame.CircleAlpha > 0 {
				dxx, dyy := px-(circle.X-circle.R*0.30), py-(circle.Y-circle.R*0.44)
				dd := math.Sqrt(dxx*dxx+dyy*dyy) / (circle.R * 0.95)
				if dd < 1 {
					s := (1 - dd)
					s = s * s * 0.52 * frame.CircleAlpha
					r0 += s
					g0 += s
					b0 += s
					a0 += s
				}
			}

			// Blob sheen: a broad dome at its upper-left so the expanding
			// rounded rect reads as a glassy water body, not a flat fill.
			if frame.BlobAlpha > 0 && dB <= pxAA {
				reach := math.Max(blob.W, blob.H) * 0.55
				dxx, dyy := px-(blob.X-blob.W*0.26), py-(blob.Y-blob.H*0.30)
				dd := math.Sqrt(dxx*dxx+dyy*dyy) / reach
				if dd < 1 {
					s := (1 - dd)
					s = s * s * 0.14 * frame.BlobAlpha
					r0 += s
					g0 += s
					b0 += s
				}
				// Pooled caustic along the bottom edge: the bubble's bottom
				// light, carried by the window's water.
				bottom := blob.Y + blob.H/2
				band := clamp01((py - (bottom - blob.H*0.16)) / (blob.H * 0.16))
				if band > 0 {
					s := band * band * 0.10 * frame.BlobAlpha
					r0 += s
					g0 += s
					b0 += s
				}
			}

			dst[i+0] = toByteF(float32(clamp01(b0 * cov)))
			dst[i+1] = toByteF(float32(clamp01(g0 * cov)))
			dst[i+2] = toByteF(float32(clamp01(r0 * cov)))
			dst[i+3] = toByteF(float32(clamp01(a0 * cov)))
		}
	}
}

// upscale enlarges a premultiplied RGBA buffer with bilinear sampling, done in
// two separable passes: horizontal into a scratch row buffer, then vertical.
// The direct four-tap form needs six multiplies per channel per pixel; the
// separable one needs four, which is what keeps a 125 % panel frame fast.
func (r *cellRaster) upscale(dst []byte, dw, dh int, src []byte, sw, sh int) {
	if sw < 1 || sh < 1 || dw < 1 || dh < 1 {
		return
	}
	if sw == dw && sh == dh {
		copy(dst, src)
		return
	}
	x0s := make([]int, dw)
	x1s := make([]int, dw)
	xws := make([]int, dw)
	for x := 0; x < dw; x++ {
		fx := (float64(x)+0.5)*float64(sw)/float64(dw) - 0.5
		if fx < 0 {
			fx = 0
		}
		if fx > float64(sw-1) {
			fx = float64(sw - 1)
		}
		i := int(fx)
		if i >= sw-1 {
			i = sw - 2
		}
		if i < 0 {
			i = 0
		}
		x0s[x] = i
		x1s[x] = i + 1
		if sw == 1 {
			x1s[x] = 0
		}
		xws[x] = int((fx - float64(i)) * 256)
	}
	y0s := make([]int, dh)
	y1s := make([]int, dh)
	yws := make([]int, dh)
	for y := 0; y < dh; y++ {
		fy := (float64(y)+0.5)*float64(sh)/float64(dh) - 0.5
		if fy < 0 {
			fy = 0
		}
		if fy > float64(sh-1) {
			fy = float64(sh - 1)
		}
		i := int(fy)
		if i >= sh-1 {
			i = sh - 2
		}
		if i < 0 {
			i = 0
		}
		y0s[y] = i
		y1s[y] = i + 1
		if sh == 1 {
			y1s[y] = 0
		}
		yws[y] = int((fy - float64(i)) * 256)
	}

	// Horizontal pass: dw × sh.
	need := dw * sh * 4
	if cap(r.temp) < need {
		r.temp = make([]byte, need)
	}
	temp := r.temp[:need]
	for y := 0; y < sh; y++ {
		in := y * sw * 4
		out := y * dw * 4
		for x := 0; x < dw; x++ {
			wx := xws[x]
			wx0 := 256 - wx
			i0 := in + x0s[x]*4
			i1 := in + x1s[x]*4
			o := out + x*4
			temp[o+0] = byte((int(src[i0])*wx0 + int(src[i1])*wx + 128) >> 8)
			temp[o+1] = byte((int(src[i0+1])*wx0 + int(src[i1+1])*wx + 128) >> 8)
			temp[o+2] = byte((int(src[i0+2])*wx0 + int(src[i1+2])*wx + 128) >> 8)
			temp[o+3] = byte((int(src[i0+3])*wx0 + int(src[i1+3])*wx + 128) >> 8)
		}
	}
	// Vertical pass: dw × dh.
	for y := 0; y < dh; y++ {
		wy := yws[y]
		wy0 := 256 - wy
		a := y0s[y] * dw * 4
		b := y1s[y] * dw * 4
		o := y * dw * 4
		for x := 0; x < dw; x++ {
			si := a + x*4
			sj := b + x*4
			di := o + x*4
			dst[di+0] = byte((int(temp[si])*wy0 + int(temp[sj])*wy + 128) >> 8)
			dst[di+1] = byte((int(temp[si+1])*wy0 + int(temp[sj+1])*wy + 128) >> 8)
			dst[di+2] = byte((int(temp[si+2])*wy0 + int(temp[sj+2])*wy + 128) >> 8)
			dst[di+3] = byte((int(temp[si+3])*wy0 + int(temp[sj+3])*wy + 128) >> 8)
		}
	}
}
