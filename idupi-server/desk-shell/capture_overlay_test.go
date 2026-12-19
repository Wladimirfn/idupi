package main

import (
	"image"
	"image/color"
	"testing"
)

func TestScreenPointKeepsNegativeOrigins(t *testing.T) {
	// A monitor left of the primary makes the virtual origin negative.
	origin := rect{X: -1920, Y: -200, W: 3840, H: 1280}
	if got := screenPoint(origin, overlayPoint{X: 100, Y: 50}); got != (overlayPoint{X: -1820, Y: -150}) {
		t.Fatalf("got %+v", got)
	}
	// A drag on the left monitor stays on the left monitor.
	start := screenPoint(origin, overlayPoint{X: 10, Y: 10})
	end := screenPoint(origin, overlayPoint{X: 500, Y: 300})
	selection, ok := normalizeDrag(start, end, origin, 6)
	if !ok || selection != (rect{X: -1910, Y: -190, W: 490, H: 290}) {
		t.Fatalf("selection = %+v ok=%v", selection, ok)
	}
}

func TestNormalizeDragClampsAndRejectsTiny(t *testing.T) {
	bounds := rect{X: -100, Y: 0, W: 1000, H: 500}
	got, ok := normalizeDrag(overlayPoint{X: 200, Y: 100}, overlayPoint{X: 50, Y: 300}, bounds, 6)
	if !ok || got != (rect{X: 50, Y: 100, W: 150, H: 200}) {
		t.Fatalf("got %+v ok=%v", got, ok)
	}
	// Any direction gives the same rectangle.
	back, ok := normalizeDrag(overlayPoint{X: 50, Y: 300}, overlayPoint{X: 200, Y: 100}, bounds, 6)
	if !ok || back != got {
		t.Fatalf("direction changed the result: %+v", back)
	}
	// Outside the desktop is clamped, not dropped.
	clamped, ok := normalizeDrag(overlayPoint{X: -500, Y: -20}, overlayPoint{X: 5000, Y: 5000}, bounds, 6)
	if !ok || clamped != bounds {
		t.Fatalf("clamped = %+v ok=%v", clamped, ok)
	}
	// A click is not a selection.
	if _, ok := normalizeDrag(overlayPoint{X: 10, Y: 10}, overlayPoint{X: 12, Y: 14}, bounds, 6); ok {
		t.Fatal("a tiny drag must not be a selection")
	}
	// No desktop, no selection.
	if _, ok := normalizeDrag(overlayPoint{}, overlayPoint{X: 10, Y: 10}, rect{}, 6); ok {
		t.Fatal("an empty desktop must not select")
	}
}

func TestWindowAtFollowsZOrder(t *testing.T) {
	windows := []overlayWindow{
		{Rect: rect{X: 0, Y: 0, W: 100, H: 100}, Title: "front"},
		{Rect: rect{X: 50, Y: 50, W: 100, H: 100}, Title: "back"},
	}
	if got := windowAt(windows, 10, 10); got != 0 {
		t.Fatalf("got %d, want the front window", got)
	}
	if got := windowAt(windows, 120, 120); got != 1 {
		t.Fatalf("got %d, want the back window", got)
	}
	if got := windowAt(windows, 500, 500); got != -1 {
		t.Fatalf("got %d, want no window", got)
	}
}

func TestClampSelection(t *testing.T) {
	bounds := rect{X: 0, Y: 0, W: 100, H: 100}
	if got := clampSelection(rect{X: -10, Y: 90, W: 50, H: 50}, bounds); got != (rect{X: 0, Y: 90, W: 40, H: 10}) {
		t.Fatalf("got %+v", got)
	}
	if got := clampSelection(rect{X: 200, Y: 200, W: 10, H: 10}, bounds); got.valid() {
		t.Fatalf("an off-screen rect must be empty, got %+v", got)
	}
}

func TestBgraOfAndDim(t *testing.T) {
	img := image.NewRGBA(image.Rect(0, 0, 2, 1))
	img.Set(0, 0, color.RGBA{R: 10, G: 20, B: 30, A: 255})
	img.Set(1, 0, color.RGBA{R: 200, G: 100, B: 50, A: 255})
	pixels, width, height := bgraOf(img)
	if width != 2 || height != 1 {
		t.Fatalf("size = %dx%d", width, height)
	}
	// BGRA order: blue, green, red, alpha.
	if pixels[0] != 30 || pixels[1] != 20 || pixels[2] != 10 || pixels[3] != 255 {
		t.Fatalf("first pixel = %v", pixels[:4])
	}
	dim := dimBGRA(pixels, 50)
	if dim[0] >= pixels[0] || dim[3] != 255 {
		t.Fatalf("dim = %v from %v", dim[:4], pixels[:4])
	}
	if dim[0] != 15 || dim[2] != 5 {
		t.Fatalf("half dim = %v", dim[:4])
	}
	// The source is untouched.
	if pixels[0] != 30 {
		t.Fatal("dim must not mutate the source")
	}
}
