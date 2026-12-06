package main

import "math"

// The floating bubble is drawn here, in pure Go, straight into a 32-bit BGRA
// buffer that the Win32 layer uploads with UpdateLayeredWindow. Keeping the
// rasteriser free of Win32 imports makes the glass orb unit-testable and
// previewable without a screen (see IDUPI_SPRITE_PREVIEW).
//
// The look is a Go port of the phone's collapsed bubble (source of truth:
// app/src/main/java/com/idupi/app/data/phone/bubble/BubbleLiquidFill.kt and
// BubbleGlassStyle.kt): a translucent glass vessel holding water with a back
// wave, a gradient front body, a bottom caustic, three rising micro-bubbles, a
// luminous meniscus, a dome specular and a rim gradient. Static layers are built
// once per state and breathing step; only the water is composited per frame.
//
// Palette values mirror app/src/main/java/com/idupi/app/ui/theme/Color.kt:
// obsidian backgrounds, indigo primary, the status inks.

type rgba struct {
	r, g, b, a float64 // 0..1
}

func rgb(hex uint32) rgba {
	return rgba{
		r: float64((hex>>16)&0xFF) / 255,
		g: float64((hex>>8)&0xFF) / 255,
		b: float64(hex&0xFF) / 255,
		a: 1,
	}
}

var (
	colObsidianTop    = rgb(0x1B253A) // surfaceElevated
	colObsidianBottom = rgb(0x090D16) // bg
	colIndigo         = rgb(0x6366F1) // primary / default theme accent
	colWhite          = rgb(0xF8FAFC)
	colPureWhite      = rgb(0xFFFFFF) // Color.WHITE, used by the glass specular
	colAmber          = rgb(0xF59E0B) // statusWorking / warnings
	colRed            = rgb(0xF43F5E) // statusError / badge
	colGreen          = rgb(0x22C55E) // statusConnected
	colShadow         = rgb(0x020617)
	colControl        = rgb(0x38BDF8) // the agent is driving the PC
)

// serverState drives the small status dot on the bubble.
type serverState int

const (
	serverUnknown serverState = iota
	serverOnline
	serverOffline
	serverUnauthorized
)

// bubbleFlash is the transient ring colour while an upload is in flight or
// just finished.
type bubbleFlash int

const (
	flashNone bubbleFlash = iota
	flashUploading
	flashSuccess
	flashError
)

// bubbleState is what the water is reacting to: the agent working, driving the
// PC, a pending approval, or the server being out of reach.
type bubbleState int

const (
	bubbleReady bubbleState = iota
	bubbleWorking
	bubbleNeedsYou
	bubbleControlling
	bubbleUnavailable
)

type bubbleOptions struct {
	Hover  bool
	Unread int
	Status serverState
	Flash  bubbleFlash
	Shadow bool
	State  bubbleState
	Trust  bool
	// Logo draws the embedded IDUPI mark over the liquid, like the phone.
	Logo bool
	// DockRight mirrors the corner marks to the left half: while the circle is
	// tucked into the right edge, that is its only visible half.
	DockRight bool
	// Accent is the shared theme accent. The zero value falls back to indigo,
	// so renderers built without settings (icons, tests) keep the old palette.
	Accent rgba
}

// Geometry, as fractions of the sprite size. The orb leaves a margin for the
// shadow and the badge, exactly like the desktop sprite it replaces.
const (
	bubbleRadiusFactor = 0.445
	bubbleShadowFactor = 0.045

	// The phone's rim is dp(1) on a 56 dp pill (~1.8% of the circle). The
	// original desktop formula (1.3% + 1 px) drew a 1.78 px rim at 60 px — too
	// heavy for the smaller sprite — so the rim is now a pure fraction with a
	// floor that keeps exactly one crisp pixel at 100% DPI.
	bubbleRimWidthFactor = 0.018
	bubbleRimWidthMin    = 1.5

	// The phone breathes the orb between 0.97 and 1.0 of its size. The desktop
	// caches one static layer per quantised step instead of rescaling per frame.
	breathSteps = 12
	breathMin   = 0.97
)

// liquidPalette holds the derived glass colours. Alphas come from
// BubbleLiquidFill's dark-theme branch, which is the desk shell's palette.
type liquidPalette struct {
	glassBody    rgba
	backWave     rgba
	frontSurface rgba
	frontDeep    rgba
	meniscus     rgba
	caustic      rgba
	domeTop      rgba
	microBubble  rgba
}

// accentForOptions returns the shared theme ink, falling back to indigo when
// the renderer was built without settings.
func accentForOptions(opts bubbleOptions) rgba {
	if opts.Accent.a > 0 {
		return withAlpha(opts.Accent, 1)
	}
	return colIndigo
}

// accentLightFor is the highlight tone derived from an accent: a 28% lift
// towards white, used by the working/hover ring and the water's secondary
// layers. Deriving it keeps every preset palette coherent without porting the
// phone's secondary tones.
func accentLightFor(accent rgba) rgba {
	return withAlpha(mix(accent, colPureWhite, 0.28), 1)
}

func newLiquidPalette(glow float64, accent rgba) liquidPalette {
	accent = withAlpha(accent, 1)
	light := accentLightFor(accent)
	return liquidPalette{
		// bg blended 18% towards the theme accent at a glassy alpha, so the
		// desktop shows through.
		glassBody:    withAlpha(mix(colObsidianBottom, accent, 0.18), 108.0/255),
		backWave:     withAlpha(mix(light, accent, 0.55), 66.0/255),
		frontSurface: withAlpha(mix(accent, colPureWhite, 0.16), 96.0/255),
		frontDeep:    withAlpha(mix(accent, light, 0.35), 142.0/255),
		meniscus:     withAlpha(mix(colPureWhite, accent, 0.24), 166.0/255),
		caustic:      withAlpha(mix(colPureWhite, accent, 0.52), 56.0/255),
		domeTop:      withAlpha(colPureWhite, 68.0/255*glow),
		microBubble:  withAlpha(mix(colPureWhite, accent, 0.25), 74.0/255),
	}
}

// bubbleBase is the cached static part of one breathing step: the glass body
// under the water, and the dome/rim/badge/status over it.
type bubbleBase struct {
	radius float64
	clipR  float64
	under  []byte // straight-alpha BGRA
	over   []byte // straight-alpha BGRA
	// caustic holds the pooled bottom light's alpha (0..255) per pixel; the
	// frame scales it by ripple energy before blending.
	caustic   []uint8
	colTop    []float64
	colBottom []float64
}

type bubbleRenderer struct {
	size      int
	opts      bubbleOptions
	fs        float64
	cx, cy    float64
	ringWidth float64
	pal       liquidPalette
	ring      rgba
	rowsFront []premulColor
	bases     [breathSteps]*bubbleBase
	// mark is the IDUPI logo's coverage mask for this sprite size (nil unless
	// opts.Logo). It already carries the phone's MARK_ALPHA.
	mark []float32
	// work is the reusable premultiplied float frame. Keeping it in float and
	// premultiplied removes every per-blend byte conversion and division.
	work []float32
}

// premulColor is a premultiplied (rgb*a) straight-alpha colour in float.
type premulColor struct {
	r, g, b, a float32
}

func premul(c rgba) premulColor {
	return premulColor{
		r: float32(c.r * c.a),
		g: float32(c.g * c.a),
		b: float32(c.b * c.a),
		a: float32(c.a),
	}
}

func premulOf(c rgba, alpha float64) premulColor {
	return premulColor{
		r: float32(c.r * alpha),
		g: float32(c.g * alpha),
		b: float32(c.b * alpha),
		a: float32(alpha),
	}
}

func newBubbleRenderer(size int, opts bubbleOptions) *bubbleRenderer {
	if size < 8 {
		size = 8
	}
	fs := float64(size)
	glow := 1.0
	if opts.State == bubbleUnavailable {
		// No glow while the server is out of reach.
		glow = 0.15
	}
	r := &bubbleRenderer{
		size:      size,
		opts:      opts,
		fs:        fs,
		cx:        fs / 2,
		cy:        fs / 2,
		ringWidth: math.Max(bubbleRimWidthMin, fs*bubbleRimWidthFactor),
		pal:       newLiquidPalette(glow, accentForOptions(opts)),
		ring:      ringColorFor(opts),
	}
	if opts.Hover {
		r.ringWidth += math.Max(0.5, fs*0.004)
	}
	if opts.State == bubbleControlling {
		// A distinct ring while the agent drives the PC: visible at a glance,
		// and the tray tooltip says it in words too.
		r.ringWidth += math.Max(0.35, fs*0.004)
	}
	if opts.Logo {
		r.mark = markMaskFor(logoBoxSize(size))
	}
	r.rowsFront = make([]premulColor, size)
	for y := 0; y < size; y++ {
		t := clamp01((float64(y) - fs*0.34) / (fs - fs*0.34))
		r.rowsFront[y] = premul(mix(r.pal.frontSurface, r.pal.frontDeep, t))
	}
	return r
}

// ringColorFor picks the ring ink: transients first, then the agent state.
// A lost server outranks everything; the agent driving the PC outranks the
// softer signals, because the owner must notice it at a glance.
//
// The calm ink is the shared theme accent and the working/hover ink its light
// tone. The amber/sky/grey state inks and the transient flash colours keep
// their fixed values.
func ringColorFor(opts bubbleOptions) rgba {
	switch opts.Flash {
	case flashUploading:
		return colAmber
	case flashSuccess:
		return colGreen
	case flashError:
		return colRed
	}
	accent := accentForOptions(opts)
	switch opts.State {
	case bubbleUnavailable:
		return withAlpha(colIndigo, 0.45)
	case bubbleControlling:
		return colControl
	case bubbleNeedsYou:
		return colAmber
	case bubbleWorking:
		return accentLightFor(accent)
	}
	if opts.Hover {
		return accentLightFor(accent)
	}
	return accent
}

// fillTargetForState is the resting water height for a state, before the
// panel's drain/absorb overrides it.
func fillTargetForState(state bubbleState) float64 {
	switch state {
	case bubbleUnavailable:
		return liquidDrainedFill
	case bubbleWorking, bubbleControlling:
		return liquidActiveFill + 0.03
	case bubbleNeedsYou:
		return liquidActiveFill
	default:
		return liquidCalmFill
	}
}

func breathScaleAt(index int) float64 {
	if index <= 0 {
		return breathMin
	}
	if index >= breathSteps-1 {
		return 1
	}
	return breathMin + (1-breathMin)*float64(index)/float64(breathSteps-1)
}

func breathIndex(scale float64) int {
	t := (scale - breathMin) / (1 - breathMin)
	index := int(math.Round(t * float64(breathSteps-1)))
	if index < 0 {
		return 0
	}
	if index > breathSteps-1 {
		return breathSteps - 1
	}
	return index
}

func (r *bubbleRenderer) baseAt(index int) *bubbleBase {
	if index < 0 {
		index = 0
	}
	if index >= breathSteps {
		index = breathSteps - 1
	}
	if r.bases[index] == nil {
		r.bases[index] = r.buildBase(breathScaleAt(index))
	}
	return r.bases[index]
}

// buildBase rasterises the static layers for one breathing step. Only edges are
// antialiased: interior pixels use one sample, boundaries use a one-pixel
// analytic coverage ramp instead of supersampling the whole sprite.
func (r *bubbleRenderer) buildBase(scale float64) *bubbleBase {
	fs := r.fs
	radius := fs * bubbleRadiusFactor * scale
	clipR := radius - r.ringWidth*0.35
	n := r.size * r.size
	base := &bubbleBase{
		radius:    radius,
		clipR:     clipR,
		under:     make([]byte, n*4),
		over:      make([]byte, n*4),
		caustic:   make([]uint8, n),
		colTop:    make([]float64, r.size),
		colBottom: make([]float64, r.size),
	}
	shadowOuter := radius + fs*bubbleShadowFactor
	domeCX, domeCY := r.cx-radius*0.28, r.cy-radius*0.42
	domeR := radius * 0.92
	causticCX, causticCY := r.cx+radius*0.08, fs-radius*0.26
	causticR := radius * 0.72

	for x := 0; x < r.size; x++ {
		dx := float64(x) + 0.5 - r.cx
		if math.Abs(dx) < clipR {
			dy := math.Sqrt(clipR*clipR - dx*dx)
			base.colTop[x] = r.cy - dy
			base.colBottom[x] = r.cy + dy
		} else {
			base.colTop[x], base.colBottom[x] = 1, 0
		}
		for y := 0; y < r.size; y++ {
			px, py := float64(x)+0.5, float64(y)+0.5
			d := math.Hypot(px-r.cx, py-r.cy)
			i := (y*r.size + x) * 4

			var under rgba
			if r.opts.Shadow && d > radius && d < shadowOuter {
				t := (d - radius) / (shadowOuter - radius)
				under = over(under, withAlpha(colShadow, 0.55*(1-t)), 1)
			}
			under = over(under, r.pal.glassBody, edgeCoverage(d, radius))
			writeRGBA(base.under[i:], under)
			if d < clipR {
				if cd := math.Hypot(px-causticCX, py-causticCY); cd < causticR {
					f := 1 - cd/causticR
					base.caustic[y*r.size+x] = uint8(math.Round(255 * r.pal.caustic.a * f))
				}
			}

			var front rgba
			if inside := edgeCoverage(d, clipR); inside > 0 {
				if dd := math.Hypot(px-domeCX, py-domeCY); dd < domeR {
					domeA := clamp01(1 - dd/domeR)
					if domeA > 0 {
						front = over(front, withAlpha(colPureWhite, r.pal.domeTop.a*domeA), inside)
					}
				}
			}
			if cov := bandCoverage(d, radius-r.ringWidth, radius); cov > 0 {
				t := clamp01((px + py - 1) / (2 * (fs - 1)))
				// The rim keeps the state ink; a slight top light gives it the
				// glass gradient without washing out the signal colour.
				band := withAlpha(mix(r.ring, colPureWhite, 0.10*(1-t)), r.ring.a)
				front = over(front, band, cov)
			}
			writePremulRGBA(base.over[i:], front)
		}
	}

	if r.opts.Unread > 0 {
		r.drawBadge(base)
	}
	if r.opts.Status != serverOnline && r.opts.Status != serverUnknown {
		r.drawStatusDot(base)
	}
	if r.opts.Trust {
		r.drawTrustMark(base)
	}
	return base
}

// markFrac mirrors a decoration's x fraction into the visible half while the
// circle is docked on the right edge. The phone does the same with
// badgeGravity/updateBadgePlacement so the badge never hides off-screen.
func (r *bubbleRenderer) markFrac(frac float64) float64 {
	if r.opts.DockRight {
		return 1 - frac
	}
	return frac
}

// drawBadge paints the unread badge: white disc, red core, then the digits.
func (r *bubbleRenderer) drawBadge(base *bubbleBase) {
	badgeR := r.fs * 0.150
	// A thinner halo than the 120 px sprite: at 60 px the old 1.5 px white
	// ring ate a third of the badge radius and the digits got crowded.
	innerR := badgeR - math.Max(1.2, r.fs*0.018)
	cx, cy := r.fs*r.markFrac(0.775), r.fs*0.225
	for y := int(cy - badgeR - 1); y <= int(cy+badgeR+1); y++ {
		for x := int(cx - badgeR - 1); x <= int(cx+badgeR+1); x++ {
			if x < 0 || y < 0 || x >= r.size || y >= r.size {
				continue
			}
			d := math.Hypot(float64(x)+0.5-cx, float64(y)+0.5-cy)
			i := (y*r.size + x) * 4
			blendPremulPixel(base.over, i, colWhite, edgeCoverage(d, badgeR))
			blendPremulPixel(base.over, i, colRed, edgeCoverage(d, innerR))
		}
	}
	drawBadgeCount(base.over, r.size, r.opts.Unread, cx, cy)
}

// drawStatusDot keeps the existing offline/unauthorized cue: a dark disc with a
// coloured centre.
func (r *bubbleRenderer) drawStatusDot(base *bubbleBase) {
	dotR := r.fs * 0.062
	cx, cy := r.fs*r.markFrac(0.775), r.fs*0.775
	dotColor := colAmber
	if r.opts.Status == serverUnauthorized {
		dotColor = colRed
	}
	for y := int(cy - dotR - 1); y <= int(cy+dotR+1); y++ {
		for x := int(cx - dotR - 1); x <= int(cx+dotR+1); x++ {
			if x < 0 || y < 0 || x >= r.size || y >= r.size {
				continue
			}
			cov := edgeCoverage(math.Hypot(float64(x)+0.5-cx, float64(y)+0.5-cy), dotR)
			if cov <= 0 {
				continue
			}
			i := (y*r.size + x) * 4
			blendPremulPixel(base.over, i, colObsidianBottom, cov)
			blendPremulPixel(base.over, i, dotColor, cov*0.72)
		}
	}
}

// trustPolygon is a lightning bolt in unit coordinates (x right, y down).
var trustPolygon = [][2]float64{
	{-0.10, -0.50},
	{0.38, -0.50},
	{0.02, -0.02},
	{0.40, -0.02},
	{-0.28, 0.50},
	{-0.02, 0.04},
	{-0.36, 0.04},
}

// drawTrustMark shows a small amber bolt so the owner sees approvals are off.
// It is supersampled 3x3 inside its own bounding box only.
func (r *bubbleRenderer) drawTrustMark(base *bubbleBase) {
	cx, cy := r.fs*r.markFrac(0.30), r.fs*0.70
	w, h := r.fs*0.15, r.fs*0.21
	x0, x1 := int(cx-w/2-1), int(cx+w/2+1)
	y0, y1 := int(cy-h/2-1), int(cy+h/2+1)
	const samples = 3
	for y := y0; y <= y1; y++ {
		for x := x0; x <= x1; x++ {
			if x < 0 || y < 0 || x >= r.size || y >= r.size {
				continue
			}
			hits := 0
			for sy := 0; sy < samples; sy++ {
				for sx := 0; sx < samples; sx++ {
					u := (float64(x) + (float64(sx)+0.5)/samples - cx) / w
					v := (float64(y) + (float64(sy)+0.5)/samples - cy) / h
					if pointInPolygon(u, v, trustPolygon) {
						hits++
					}
				}
			}
			if hits == 0 {
				continue
			}
			cov := float64(hits) / (samples * samples)
			blendPremulPixel(base.over, (y*r.size+x)*4, withAlpha(colAmber, 0.95), cov)
		}
	}
}

// renderFrame composites one animated frame in straight-alpha BGRA.
func (r *bubbleRenderer) renderFrame(snap liquidSnapshot, breathScale float64) []byte {
	out := make([]byte, r.size*r.size*4)
	r.renderIntoPremultiplied(out, snap, breathScale)
	unpremultiplyBGRA(out)
	return out
}

// renderIntoPremultiplied composites one frame as premultiplied BGRA, which is
// exactly what UpdateLayeredWindow expects. All blending happens on a reusable
// float32 buffer, so no blend does a byte conversion or a division.
func (r *bubbleRenderer) renderIntoPremultiplied(dst []byte, snap liquidSnapshot, breathScale float64) {
	n := r.size * r.size * 4
	if cap(r.work) < n {
		r.work = make([]float32, n)
	}
	buf := r.work[:n]
	base := r.baseAt(breathIndex(breathScale))

	expandPremultiplied(buf, base.under)
	r.fillWater(buf, base, snap)
	r.drawMicroBubbles(buf, base, snap)
	r.drawMeniscus(buf, base, snap)
	if len(r.mark) > 0 {
		r.drawLogo(buf)
	}
	compositeOverlay(buf, base.over)
	writePremultipliedBytes(dst, buf)
}

// fillWater draws the back wave and, in the same column pass, the front body
// with its vertical gradient and bottom caustic. The back wave only fills the
// thin band that the front body will not cover.
func (r *bubbleRenderer) fillWater(buf []float32, base *bubbleBase, snap liquidSnapshot) {
	fs := r.fs
	waterBaseY := fs - fs*snap.FillLevel
	tiltSlope := math.Tan(snap.TiltRadians) * fs * 0.56
	baseAmp := fs * (0.042 + snap.RippleEnergy*0.046)
	backColor := premul(r.pal.backWave)
	causticFactor := float64(0.65 + snap.RippleEnergy*0.35)
	causticCol := r.pal.caustic

	for x := 0; x < r.size; x++ {
		top, bottom := base.colTop[x], base.colBottom[x]
		if bottom <= top {
			continue
		}
		nx := (float64(x) + 0.5) / fs
		frontY := liquidSurfaceY(nx, waterBaseY, tiltSlope, baseAmp, snap.PrimaryPhase, snap.SecondaryPhase*1.15)
		backY := liquidSurfaceY(nx, waterBaseY-fs*0.028, -tiltSlope*0.52, baseAmp*0.82, snap.SecondaryPhase, -snap.PrimaryPhase*0.7)

		// Back band: only the sliver above the front surface is ever visible.
		if bandEnd := math.Min(frontY+0.5, bottom); backY < bandEnd {
			start := math.Max(backY, top)
			if start < bandEnd {
				y0 := int(math.Floor(start))
				covTop := float32(1 - (start - math.Floor(start)))
				for y := y0; y < int(bandEnd); y++ {
					cov := float32(1)
					if y == y0 {
						cov = covTop
					}
					blendFloat(buf, (y*r.size+x)*4, backColor, cov)
				}
			}
		}

		// Front body, its vertical gradient and the pooled bottom caustic.
		start := math.Max(frontY, top)
		if start >= bottom {
			continue
		}
		y0 := int(math.Floor(start))
		covTop := float32(1 - (start - math.Floor(start)))
		for y := y0; y < int(bottom); y++ {
			cov := float32(1)
			if y == y0 {
				cov = covTop
			}
			i := (y*r.size + x) * 4
			blendFloat(buf, i, r.rowsFront[y], cov)
			if a := base.caustic[y*r.size+x]; a > 0 {
				alpha := float32(float64(a)/255*causticFactor) * cov
				blendFloat(buf, i, premulOf(causticCol, float64(alpha)), 1)
			}
		}
	}
}

func (r *bubbleRenderer) drawMicroBubbles(buf []float32, base *bubbleBase, snap liquidSnapshot) {
	fs := r.fs
	waterBaseY := fs - fs*snap.FillLevel
	tiltSlope := math.Tan(snap.TiltRadians) * fs * 0.56
	waterDepth := fs - waterBaseY
	if waterDepth < fs*0.16 {
		return
	}
	phase := snap.AmbientPhase / liquidTwoPi
	stroke := math.Max(r.ringWidth*0.65, 0.8)
	for index := 0; index < 3; index++ {
		cycle := math.Mod(phase+float64(index)*0.37, 1)
		if cycle < 0 {
			cycle++
		}
		nx := 0.28 + float64(index)*0.22 + math.Sin(snap.PrimaryPhase+float64(index)*2.1)*0.04
		localSurface := waterBaseY + (nx-0.5)*tiltSlope
		travel := math.Max(fs-localSurface-fs*0.08, 0)
		if travel <= 2 {
			continue
		}
		y := fs - fs*0.05 - cycle*travel
		fade := clamp01(math.Sin(cycle * math.Pi))
		radius := math.Max(1.3, fs*(0.018+float64(index%2)*0.009))
		color := withAlpha(r.pal.microBubble, r.pal.microBubble.a*fade)
		drawRing(buf, r.size, base.clipR, nx*fs, y, radius, stroke, color)
	}
}

func (r *bubbleRenderer) drawMeniscus(buf []float32, base *bubbleBase, snap liquidSnapshot) {
	fs := r.fs
	waterBaseY := fs - fs*snap.FillLevel
	tiltSlope := math.Tan(snap.TiltRadians) * fs * 0.56
	baseAmp := fs * (0.042 + snap.RippleEnergy*0.046)
	stroke := math.Max(r.ringWidth*1.15, 1.2)
	color := premul(r.pal.meniscus)
	for x := 0; x < r.size; x++ {
		top, bottom := base.colTop[x], base.colBottom[x]
		if bottom <= top {
			continue
		}
		nx := (float64(x) + 0.5) / fs
		surface := liquidSurfaceY(nx, waterBaseY, tiltSlope, baseAmp, snap.PrimaryPhase, snap.SecondaryPhase*1.15)
		lo, hi := surface-stroke/2, surface+stroke/2
		for y := int(math.Floor(lo)); y <= int(math.Ceil(hi)); y++ {
			if y < 0 || y >= r.size {
				continue
			}
			if float64(y)+0.5 < top || float64(y)+0.5 > bottom {
				continue
			}
			if cov := overlapSpan(float64(y), float64(y)+1, lo, hi); cov > 0 {
				blendFloat(buf, (y*r.size+x)*4, color, float32(cov))
			}
		}
	}
}

// logoBoxSize is the square the mark is fitted into. The phone insets the mark
// 13 dp inside its 56 dp pill (a 30 dp box, ~54%); half the desktop sprite
// keeps that visual weight and stays legible at the 60 px bubble.
func logoBoxSize(size int) int {
	box := int(math.Round(float64(size) * 0.5))
	if box < 4 {
		box = 4
	}
	if box > size {
		box = size
	}
	return box
}

// drawLogo composites the IDUPI mark over the animated liquid and under the
// glass overlay (dome, rim, badge), so the badge and the specular stay crisp on
// top of it. The mask is white coverage, so the premultiplied source is
// (a, a, a, a): no straight-alpha conversion happens here.
func (r *bubbleRenderer) drawLogo(buf []float32) {
	box := logoBoxSize(r.size)
	if len(r.mark) != box*box {
		return
	}
	left := (r.size - box) / 2
	top := (r.size - box) / 2
	for y := 0; y < box; y++ {
		for x := 0; x < box; x++ {
			a := r.mark[y*box+x]
			if a <= 0 {
				continue
			}
			blendFloat(buf, ((top+y)*r.size+left+x)*4, premulColor{r: a, g: a, b: a, a: a}, 1)
		}
	}
}

// drawRing paints a stroked circle clipped to the orb's inner circle, so a
// micro-bubble can never leak onto the shadow outside the glass.
func drawRing(buf []float32, size int, clipR, cx, cy, radius, stroke float64, color rgba) {
	lo, hi := radius-stroke/2, radius+stroke/2
	orbCX, orbCY := float64(size)/2, float64(size)/2
	src := premul(color)
	for y := int(cy - hi - 1); y <= int(cy+hi+1); y++ {
		for x := int(cx - hi - 1); x <= int(cx+hi+1); x++ {
			if x < 0 || y < 0 || x >= size || y >= size {
				continue
			}
			pxX, pxY := float64(x)+0.5, float64(y)+0.5
			cov := bandCoverage(math.Hypot(pxX-cx, pxY-cy), lo, hi)
			if cov <= 0 {
				continue
			}
			if math.Hypot(pxX-orbCX, pxY-orbCY) > clipR {
				continue
			}
			blendFloat(buf, (y*size+x)*4, src, float32(cov))
		}
	}
}

// compositeOverlay blends the cached overlay (dome, rim, badge, marks) over the
// animated water. The overlay is premultiplied, so the blend is four multiplies
// per channel; fully transparent pixels are skipped.
func compositeOverlay(buf []float32, overlay []byte) {
	const inv255 = 1.0 / 255
	for i := 0; i+3 < len(overlay); i += 4 {
		a := float32(overlay[i+3]) * inv255
		if a == 0 {
			continue
		}
		inv := 1 - a
		buf[i+0] = buf[i+0]*inv + float32(overlay[i+0])*inv255
		buf[i+1] = buf[i+1]*inv + float32(overlay[i+1])*inv255
		buf[i+2] = buf[i+2]*inv + float32(overlay[i+2])*inv255
		buf[i+3] = buf[i+3]*inv + a
	}
}

// blendFloat composites a premultiplied source over the premultiplied float
// buffer with a coverage multiplier.
func blendFloat(buf []float32, i int, src premulColor, coverage float32) {
	sa := src.a * coverage
	if sa <= 0 {
		return
	}
	inv := 1 - sa
	buf[i+0] = buf[i+0]*inv + src.b*coverage
	buf[i+1] = buf[i+1]*inv + src.g*coverage
	buf[i+2] = buf[i+2]*inv + src.r*coverage
	buf[i+3] = buf[i+3]*inv + sa
}

// expandPremultiplied loads a straight-alpha byte layer into the float buffer,
// premultiplying as it copies.
func expandPremultiplied(dst []float32, src []byte) {
	const inv255 = 1.0 / 255
	for i := 0; i+3 < len(src); i += 4 {
		a := float32(src[i+3]) * inv255
		dst[i+0] = float32(src[i+0]) * inv255 * a
		dst[i+1] = float32(src[i+1]) * inv255 * a
		dst[i+2] = float32(src[i+2]) * inv255 * a
		dst[i+3] = a
	}
}

func writePremultipliedBytes(dst []byte, buf []float32) {
	for i := 0; i+3 < len(dst); i += 4 {
		dst[i+0] = toByteF(buf[i+0])
		dst[i+1] = toByteF(buf[i+1])
		dst[i+2] = toByteF(buf[i+2])
		dst[i+3] = toByteF(buf[i+3])
	}
}

// blendPremulPixel composites a straight-alpha colour over a premultiplied
// byte layer. It is used while building the static overlay, not per frame.
func blendPremulPixel(px []byte, i int, src rgba, coverage float64) {
	sa := src.a * coverage
	if sa <= 0 {
		return
	}
	const inv255 = 1.0 / 255
	inv := 1 - sa
	px[i+0] = toByte(float64(px[i+0])*inv255*inv + src.b*sa)
	px[i+1] = toByte(float64(px[i+1])*inv255*inv + src.g*sa)
	px[i+2] = toByte(float64(px[i+2])*inv255*inv + src.r*sa)
	px[i+3] = toByte(float64(px[i+3])*inv255 + sa)
}

func writeRGBA(px []byte, c rgba) {
	px[0] = toByte(c.b)
	px[1] = toByte(c.g)
	px[2] = toByte(c.r)
	px[3] = toByte(c.a)
}

func writePremulRGBA(px []byte, c rgba) {
	px[0] = toByte(c.b * c.a)
	px[1] = toByte(c.g * c.a)
	px[2] = toByte(c.r * c.a)
	px[3] = toByte(c.a)
}

func toByteF(v float32) byte {
	if v <= 0 {
		return 0
	}
	if v >= 1 {
		return 255
	}
	return byte(v*255 + 0.5)
}

// renderBubble returns size*size pixels in BGRA order with straight (not
// premultiplied) alpha, at the resting state for opts. Used by the tray/app
// icons and the tests; the layered window path renders premultiplied directly.
func renderBubble(size int, opts bubbleOptions) []byte {
	if size < 8 {
		size = 8
	}
	r := newBubbleRenderer(size, opts)
	snap := liquidSnapshot{
		SecondaryPhase: 1.9,
		AmbientPhase:   0.6,
		FillLevel:      fillTargetForState(opts.State),
	}
	return r.renderFrame(snap, 1)
}

// renderIcon returns a tray/app icon: the orb without shadow, badge or dot, at
// the requested square size.
func renderIcon(size int) []byte {
	return renderBubble(size, bubbleOptions{State: bubbleReady})
}

// unpremultiplyBGRA turns the renderer's premultiplied frame into the
// straight-alpha form the PNG previews and Win32 icons consume. Fully
// transparent pixels stay black, not NaN.
func unpremultiplyBGRA(px []byte) {
	for i := 0; i+3 < len(px); i += 4 {
		a := px[i+3]
		if a == 0 {
			px[i+0], px[i+1], px[i+2] = 0, 0, 0
			continue
		}
		if a == 255 {
			continue
		}
		inv := 255.0 / float64(a)
		px[i+0] = clampByte(float64(px[i+0]) * inv)
		px[i+1] = clampByte(float64(px[i+1]) * inv)
		px[i+2] = clampByte(float64(px[i+2]) * inv)
	}
}

// clampByte rounds a 0..255 value and clamps it.
func clampByte(v float64) byte {
	if v <= 0 {
		return 0
	}
	if v >= 255 {
		return 255
	}
	return byte(v + 0.5)
}

// edgeCoverage returns a one-pixel analytic coverage ramp for a disc edge.
func edgeCoverage(d, radius float64) float64 {
	return clamp01(radius + 0.5 - d)
}

// bandCoverage returns the coverage of an annulus band [lo,hi] at distance d.
func bandCoverage(d, lo, hi float64) float64 {
	if hi <= lo || d < lo-0.5 || d > hi+0.5 {
		return 0
	}
	return clamp01(math.Min(d-lo, hi-d) + 0.5)
}

// overlapSpan is how much of [a0,a1] lies inside [b0,b1].
func overlapSpan(a0, a1, b0, b1 float64) float64 {
	return math.Max(0, math.Min(a1, b1)-math.Max(a0, b0))
}

func pointInPolygon(x, y float64, poly [][2]float64) bool {
	inside := false
	j := len(poly) - 1
	for i := 0; i < len(poly); i++ {
		yi, yj := poly[i][1], poly[j][1]
		if (yi > y) != (yj > y) {
			xi, xj := poly[i][0], poly[j][0]
			if x < (xj-xi)*(y-yi)/(yj-yi)+xi {
				inside = !inside
			}
		}
		j = i
	}
	return inside
}

func mix(a, b rgba, t float64) rgba {
	return rgba{
		r: a.r + (b.r-a.r)*t,
		g: a.g + (b.g-a.g)*t,
		b: a.b + (b.b-a.b)*t,
		a: a.a + (b.a-a.a)*t,
	}
}

func withAlpha(c rgba, a float64) rgba {
	c.a = clamp01(a)
	return c
}

// over composites src over dst in straight-alpha space.
func over(dst, src rgba, coverage float64) rgba {
	sa := clamp01(src.a * coverage)
	if sa <= 0 {
		return dst
	}
	outA := sa + dst.a*(1-sa)
	if outA <= 0 {
		return rgba{}
	}
	return rgba{
		r: (src.r*sa + dst.r*dst.a*(1-sa)) / outA,
		g: (src.g*sa + dst.g*dst.a*(1-sa)) / outA,
		b: (src.b*sa + dst.b*dst.a*(1-sa)) / outA,
		a: outA,
	}
}

func clamp01(v float64) float64 {
	if v < 0 {
		return 0
	}
	if v > 1 {
		return 1
	}
	return v
}

func toByte(v float64) byte {
	if v <= 0 {
		return 0
	}
	if v >= 1 {
		return 255
	}
	return byte(v*255 + 0.5)
}

// digitGlyphs is a hand-coded 3x5 font for the badge count. No font library,
// no text rendering dependency, and it is trivial to test.
var digitGlyphs = map[byte][5][3]byte{
	'0': {{1, 1, 1}, {1, 0, 1}, {1, 0, 1}, {1, 0, 1}, {1, 1, 1}},
	'1': {{0, 0, 1}, {0, 1, 1}, {0, 0, 1}, {0, 0, 1}, {0, 1, 1}},
	'2': {{1, 1, 1}, {0, 0, 1}, {1, 1, 1}, {1, 0, 0}, {1, 1, 1}},
	'3': {{1, 1, 1}, {0, 0, 1}, {1, 1, 1}, {0, 0, 1}, {1, 1, 1}},
	'4': {{1, 0, 1}, {1, 0, 1}, {1, 1, 1}, {0, 0, 1}, {0, 0, 1}},
	'5': {{1, 1, 1}, {1, 0, 0}, {1, 1, 1}, {0, 0, 1}, {1, 1, 1}},
	'6': {{1, 1, 1}, {1, 0, 0}, {1, 1, 1}, {1, 0, 1}, {1, 1, 1}},
	'7': {{1, 1, 1}, {0, 0, 1}, {0, 0, 1}, {0, 0, 1}, {0, 0, 1}},
	'8': {{1, 1, 1}, {1, 0, 1}, {1, 1, 1}, {1, 0, 1}, {1, 1, 1}},
	'9': {{1, 1, 1}, {1, 0, 1}, {1, 1, 1}, {0, 0, 1}, {1, 1, 1}},
	'+': {{0, 0, 0}, {0, 1, 0}, {1, 1, 1}, {0, 1, 0}, {0, 0, 0}},
}

// badgeText is the count shown on the badge: 1..99, or "9+"-style saturation
// at 99+ (the glyph set covers it).
func badgeText(n int) string {
	if n <= 0 {
		return ""
	}
	if n > 99 {
		n = 99
	}
	if n < 10 {
		return string(rune('0' + n))
	}
	return string([]rune{rune('0' + n/10), rune('0' + n%10)})
}

func drawBadgeCount(px []byte, size int, n int, badgeCX, badgeCY float64) {
	text := badgeText(n)
	if text == "" {
		return
	}
	scale := size / 40
	if scale < 2 {
		scale = 2
	}
	glyphW, glyphH, gap := 3*scale, 5*scale, scale
	width := len(text)*glyphW + (len(text)-1)*gap
	startX := int(badgeCX) - width/2
	startY := int(badgeCY) - glyphH/2

	for idx := 0; idx < len(text); idx++ {
		glyph, ok := digitGlyphs[text[idx]]
		if !ok {
			continue
		}
		ox := startX + idx*(glyphW+gap)
		for gy := 0; gy < 5; gy++ {
			for gx := 0; gx < 3; gx++ {
				if glyph[gy][gx] == 0 {
					continue
				}
				for sy := 0; sy < scale; sy++ {
					for sx := 0; sx < scale; sx++ {
						x := ox + gx*scale + sx
						y := startY + gy*scale + sy
						if x < 0 || y < 0 || x >= size || y >= size {
							continue
						}
						i := (y*size + x) * 4
						// White pixels are opaque, so straight alpha matches premultiplied.
						px[i+0], px[i+1], px[i+2], px[i+3] = 255, 255, 255, 255
					}
				}
			}
		}
	}
}
