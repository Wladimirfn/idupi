package main

// Pure geometry, hit-testing and pixel preparation for the native capture
// overlay. The Win32 window lives in capture_overlay_windows.go; everything
// here is testable without a display.

import "image"

// overlayWindow is one visible top-level window in z-order (index 0 is the
// front-most), in physical screen pixels.
type overlayWindow struct {
	Rect  rect
	Title string
}

// overlayPoint is a position in physical screen pixels.
type overlayPoint struct{ X, Y int32 }

func minI32(a, b int32) int32 {
	if a < b {
		return a
	}
	return b
}

func maxI32(a, b int32) int32 {
	if a > b {
		return a
	}
	return b
}

func clampI32(value, lo, hi int32) int32 {
	if value < lo {
		return lo
	}
	if value > hi {
		return hi
	}
	return value
}

// screenPoint moves a window-client point into the physical desktop frame.
// The overlay's client origin is the virtual desktop origin, which is negative
// when a monitor sits left of or above the primary one.
func screenPoint(origin rect, p overlayPoint) overlayPoint {
	return overlayPoint{X: origin.X + p.X, Y: origin.Y + p.Y}
}

// normalizeDrag turns one drag, in any direction, into a rectangle clamped to
// the captured desktop. A drag smaller than min in either axis is a click, not
// a selection.
func normalizeDrag(start, end overlayPoint, bounds rect, min int32) (rect, bool) {
	if !bounds.valid() {
		return rect{}, false
	}
	x1 := clampI32(minI32(start.X, end.X), bounds.X, bounds.X+bounds.W)
	y1 := clampI32(minI32(start.Y, end.Y), bounds.Y, bounds.Y+bounds.H)
	x2 := clampI32(maxI32(start.X, end.X), bounds.X, bounds.X+bounds.W)
	y2 := clampI32(maxI32(start.Y, end.Y), bounds.Y, bounds.Y+bounds.H)
	selection := rect{X: x1, Y: y1, W: x2 - x1, H: y2 - y1}
	if selection.W < min || selection.H < min {
		return rect{}, false
	}
	return selection, true
}

// windowAt returns the front-most window containing the point, or -1. The
// slice is already in z-order, so the first hit is the visible one.
func windowAt(windows []overlayWindow, x, y int32) int {
	for index, win := range windows {
		r := win.Rect
		if x >= r.X && x < r.X+r.W && y >= r.Y && y < r.Y+r.H {
			return index
		}
	}
	return -1
}

// clampSelection limits a window or drag rectangle to the captured desktop.
func clampSelection(r, bounds rect) rect {
	if !bounds.valid() {
		return rect{}
	}
	x1 := clampI32(r.X, bounds.X, bounds.X+bounds.W)
	y1 := clampI32(r.Y, bounds.Y, bounds.Y+bounds.H)
	x2 := clampI32(r.X+r.W, bounds.X, bounds.X+bounds.W)
	y2 := clampI32(r.Y+r.H, bounds.Y, bounds.Y+bounds.H)
	if x2 <= x1 || y2 <= y1 {
		return rect{}
	}
	return rect{X: x1, Y: y1, W: x2 - x1, H: y2 - y1}
}

// bgraOf converts a decoded capture to the top-down BGRA rows GDI expects,
// and reports its size. The common image types are copied row by row without
// the per-pixel image.Image interface call.
func bgraOf(img image.Image) ([]byte, int, int) {
	bounds := img.Bounds()
	width, height := bounds.Dx(), bounds.Dy()
	switch src := img.(type) {
	case *image.NRGBA:
		out := make([]byte, width*height*4)
		for y := 0; y < height; y++ {
			row := src.Pix[src.PixOffset(bounds.Min.X, bounds.Min.Y+y):]
			dst := out[y*width*4 : (y+1)*width*4]
			for x := 0; x < width; x++ {
				i := x * 4
				dst[i] = row[i+2]
				dst[i+1] = row[i+1]
				dst[i+2] = row[i]
				dst[i+3] = row[i+3]
			}
		}
		return out, width, height
	case *image.RGBA:
		out := make([]byte, width*height*4)
		for y := 0; y < height; y++ {
			row := src.Pix[src.PixOffset(bounds.Min.X, bounds.Min.Y+y):]
			dst := out[y*width*4 : (y+1)*width*4]
			for x := 0; x < width; x++ {
				i := x * 4
				dst[i] = row[i+2]
				dst[i+1] = row[i+1]
				dst[i+2] = row[i]
				dst[i+3] = row[i+3]
			}
		}
		return out, width, height
	}
	out := make([]byte, 0, width*height*4)
	for y := bounds.Min.Y; y < bounds.Max.Y; y++ {
		for x := bounds.Min.X; x < bounds.Max.X; x++ {
			r, g, b, a := img.At(x, y).RGBA()
			out = append(out, byte(b>>8), byte(g>>8), byte(r>>8), byte(a>>8))
		}
	}
	return out, width, height
}

// dimBGRA darkens a copy of the pixels so the unselected desktop recedes while
// the selected region stays bright. percent is how much light is removed.
func dimBGRA(src []byte, percent int) []byte {
	if percent < 0 {
		percent = 0
	}
	if percent > 100 {
		percent = 100
	}
	keep := uint32(100-percent) * 255 / 100
	out := make([]byte, len(src))
	scaled := func(value byte) byte {
		return byte((uint32(value)*keep + 127) / 255)
	}
	for index := 0; index+3 < len(src); index += 4 {
		out[index] = scaled(src[index])
		out[index+1] = scaled(src[index+1])
		out[index+2] = scaled(src[index+2])
		out[index+3] = 255
	}
	return out
}
