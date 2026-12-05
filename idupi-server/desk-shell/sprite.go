package main

import "math"

// The floating bubble is drawn here, in pure Go, straight into a 32-bit BGRA
// buffer that the Win32 layer uploads with UpdateLayeredWindow. Keeping the
// rasteriser free of Win32 imports makes the identity (the IDUPI water drop on
// obsidian) unit-testable and previewable without a screen.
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
	colIndigo         = rgb(0x6366F1) // primary
	colIndigoLight    = rgb(0x818CF8)
	colDrop           = rgb(0xA5B4FC)
	colWhite          = rgb(0xF8FAFC)
	colAmber          = rgb(0xF59E0B) // statusWorking
	colRed            = rgb(0xF43F5E) // statusError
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

type bubbleOptions struct {
	Hover       bool
	Unread      int
	Status      serverState
	Flash       bubbleFlash
	Shadow      bool
	Controlling bool
}

// renderBubble returns size*size pixels in BGRA order with straight (not
// premultiplied) alpha. The caller premultiplies before UpdateLayeredWindow.
func renderBubble(size int, opts bubbleOptions) []byte {
	if size < 8 {
		size = 8
	}
	fs := float64(size)
	cx, cy := fs/2, fs/2
	radius := fs * 0.445
	ringWidth := fs*0.013 + 1
	if opts.Hover {
		ringWidth = fs*0.02 + 1
	}

	ringColor := colIndigo
	switch opts.Flash {
	case flashUploading:
		ringColor = colAmber
	case flashSuccess:
		ringColor = colGreen
	case flashError:
		ringColor = colRed
	}
	if opts.Controlling && opts.Flash == flashNone {
		// A distinct ring while the agent drives the PC: visible at a glance,
		// and the tray tooltip says it in words too.
		ringColor = colControl
		ringWidth += fs * 0.005
	}
	if opts.Hover && opts.Flash == flashNone && !opts.Controlling {
		ringColor = colIndigoLight
	}

	// The water drop: a filled circle plus the tangent triangle that forms the
	// tip. Values are fractions of the bubble size.
	dropCY := fs * 0.545
	dropR := fs * 0.168
	apexY := fs * 0.215
	dropApex := point{cx, apexY}
	tip1, tip2 := tangentPoints(dropApex, point{cx, dropCY}, dropR)

	badgeR := fs * 0.150
	badgeInnerR := badgeR - math.Max(1.5, fs*0.02)
	badgeCX, badgeCY := fs*0.775, fs*0.225
	dotR := fs * 0.055
	dotCX, dotCY := fs*0.775, fs*0.775

	out := make([]byte, size*size*4)
	const samples = 4
	const inv = 1.0 / (samples * samples)

	for py := 0; py < size; py++ {
		for px := 0; px < size; px++ {
			var circleCov, ringCov, dropCov, badgeCov, badgeInnerCov, dotCov, shadowCov float64
			for sy := 0; sy < samples; sy++ {
				for sx := 0; sx < samples; sx++ {
					x := float64(px) + (float64(sx)+0.5)/samples
					y := float64(py) + (float64(sy)+0.5)/samples
					dx, dy := x-cx, y-cy
					d2 := dx*dx + dy*dy
					if d2 <= radius*radius {
						circleCov += inv
						if d2 >= (radius-ringWidth)*(radius-ringWidth) {
							ringCov += inv
						}
					} else if opts.Shadow {
						// Soft drop shadow just outside the ring.
						outer := radius + fs*0.045
						if d2 <= outer*outer {
							t := (math.Sqrt(d2) - radius) / (outer - radius)
							shadowCov += inv * (1 - t)
						}
					}
					if pointInDrop(x, y, point{cx, dropCY}, dropR, dropApex, tip1, tip2) {
						dropCov += inv
					}
					bdx, bdy := x-badgeCX, y-badgeCY
					if opts.Unread > 0 && bdx*bdx+bdy*bdy <= badgeR*badgeR {
						badgeCov += inv
						if bdx*bdx+bdy*bdy <= badgeInnerR*badgeInnerR {
							badgeInnerCov += inv
						}
					}
					ddx, ddy := x-dotCX, y-dotCY
					if opts.Status != serverOnline && opts.Status != serverUnknown &&
						ddx*ddx+ddy*ddy <= dotR*dotR {
						dotCov += inv
					}
				}
			}

			// Vertical gradient inside the circle, plus a faint top-left sheen.
			t := (float64(py) - (cy - radius)) / (2 * radius)
			if t < 0 {
				t = 0
			} else if t > 1 {
				t = 1
			}
			base := mix(colObsidianTop, colObsidianBottom, t)
			sheen := 0.10 * clamp01(1-(distance(float64(px), float64(py), cx-radius*0.35, cy-radius*0.45)/(radius*1.3)))
			base = add(base, rgba{sheen, sheen, sheen, 0})

			var c rgba
			c = over(c, withAlpha(colShadow, 0.55), shadowCov)
			c = over(c, base, circleCov)
			c = over(c, ringColor, ringCov)
			c = over(c, colDrop, dropCov*0.98)

			// Highlight inside the lower-left of the drop for volume.
			if dropCov > 0 {
				hlX, hlY := cx-fs*0.035, dropCY+fs*0.045
				hl := clamp01(1 - distance(float64(px), float64(py), hlX, hlY)/(fs*0.045))
				if hl > 0 {
					c = over(c, rgba{1, 1, 1, 0.20 * hl * dropCov}, 1)
				}
			}

			if badgeCov > 0 {
				c = over(c, colWhite, badgeCov)
				c = over(c, colRed, badgeInnerCov)
			}
			if dotCov > 0 {
				dotColor := colAmber
				if opts.Status == serverUnauthorized {
					dotColor = colRed
				}
				c = over(c, colObsidianBottom, dotCov)
				// Slightly smaller coloured centre inside the dark rim.
				c = over(c, dotColor, dotCov*0.72)
			}

			i := (py*size + px) * 4
			out[i+0] = toByte(c.b)
			out[i+1] = toByte(c.g)
			out[i+2] = toByte(c.r)
			out[i+3] = toByte(c.a)
		}
	}

	// The badge digits are painted last, in white, straight over the badge.
	if opts.Unread > 0 {
		drawBadgeCount(out, size, opts.Unread, badgeCX, badgeCY)
	}
	return out
}

// renderIcon returns a tray/app icon: the bubble without shadow, badge or dot,
// at the requested square size.
func renderIcon(size int) []byte {
	if size < 8 {
		size = 8
	}
	return renderBubble(size, bubbleOptions{Shadow: false})
}

// premultiplyBGRA converts straight BGRA to the premultiplied form
// UpdateLayeredWindow expects.
func premultiplyBGRA(px []byte) {
	for i := 0; i+3 < len(px); i += 4 {
		a := uint32(px[i+3])
		px[i+0] = byte(uint32(px[i+0]) * a / 255)
		px[i+1] = byte(uint32(px[i+1]) * a / 255)
		px[i+2] = byte(uint32(px[i+2]) * a / 255)
	}
}

type point struct{ x, y float64 }

// tangentPoints returns the two points where the tangent lines from apex touch
// the circle centred at c with radius r. When the apex is inside the circle the
// drop degenerates to the circle (both points equal the apex).
func tangentPoints(apex, c point, r float64) (point, point) {
	dx, dy := c.x-apex.x, c.y-apex.y
	d := math.Hypot(dx, dy)
	if d <= r {
		return apex, apex
	}
	// v points from the centre towards the apex; the tangency points sit at
	// +/- the angle theta = acos(r/d) around -v.
	vx, vy := -dx/d, -dy/d
	cosT, sinT := r/d, math.Sqrt(1-(r/d)*(r/d))
	p1 := point{
		x: c.x + r*(vx*cosT-vy*sinT),
		y: c.y + r*(vy*cosT+vx*sinT),
	}
	p2 := point{
		x: c.x + r*(vx*cosT+vy*sinT),
		y: c.y + r*(vy*cosT-vx*sinT),
	}
	return p1, p2
}

func pointInDrop(x, y float64, c point, r float64, apex, t1, t2 point) bool {
	dx, dy := x-c.x, y-c.y
	if dx*dx+dy*dy <= r*r {
		return true
	}
	return pointInTriangle(point{x, y}, apex, t1, t2)
}

func pointInTriangle(p, a, b, c point) bool {
	d1 := sign(p, a, b)
	d2 := sign(p, b, c)
	d3 := sign(p, c, a)
	hasNeg := d1 < 0 || d2 < 0 || d3 < 0
	hasPos := d1 > 0 || d2 > 0 || d3 > 0
	return !(hasNeg && hasPos)
}

func sign(p1, p2, p3 point) float64 {
	return (p1.x-p3.x)*(p2.y-p3.y) - (p2.x-p3.x)*(p1.y-p3.y)
}

func distance(x1, y1, x2, y2 float64) float64 {
	return math.Hypot(x1-x2, y1-y2)
}

func mix(a, b rgba, t float64) rgba {
	return rgba{
		r: a.r + (b.r-a.r)*t,
		g: a.g + (b.g-a.g)*t,
		b: a.b + (b.b-a.b)*t,
		a: a.a + (b.a-a.a)*t,
	}
}

func add(a, b rgba) rgba {
	return rgba{r: a.r + b.r, g: a.g + b.g, b: a.b + b.b, a: a.a}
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
						// White pixels are premultiplied already (a=255).
						px[i+0], px[i+1], px[i+2], px[i+3] = 255, 255, 255, 255
					}
				}
			}
		}
	}
}
