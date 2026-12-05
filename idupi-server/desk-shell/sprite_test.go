package main

import (
	"bytes"
	"image"
	"image/color"
	"image/png"
	"os"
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
	// The centre lands inside the water drop and must be opaque.
	_, _, _, a := pixelAt(bgra, size, size/2, size/2)
	if a != 255 {
		t.Errorf("centre alpha = %d, want 255", a)
	}
}

func TestRenderBubbleRingIsIndigo(t *testing.T) {
	const size = 100
	bgra := renderBubble(size, bubbleOptions{})
	// Walk into the circle from the left and find the first opaque pixel: it
	// must be the indigo ring, not the dark fill.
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
	offset := float64(size) * 0.15 * 0.55
	bx := int(float64(size)*0.775) - int(offset) // inside the badge, left of the digits
	by := int(float64(size) * 0.225)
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

func TestPremultiplyBGRA(t *testing.T) {
	px := []byte{200, 100, 50, 128, 255, 255, 255, 0}
	premultiplyBGRA(px)
	if px[3] != 128 {
		t.Errorf("alpha changed to %d", px[3])
	}
	// 200*128/255 = 100, 100*128/255 = 50, 50*128/255 = 25.
	if px[0] != 100 || px[1] != 50 || px[2] != 25 {
		t.Errorf("premultiplied = %v", px[:4])
	}
	if px[4] != 0 || px[5] != 0 || px[6] != 0 {
		t.Errorf("transparent pixel gained colour: %v", px[4:8])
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

// TestRenderPreview writes the sprites as PNGs when IDUPI_SPRITE_PREVIEW points
// at a directory. It is skipped otherwise, so a normal run never touches disk
// outside t.TempDir.
func TestRenderPreview(t *testing.T) {
	dir := os.Getenv("IDUPI_SPRITE_PREVIEW")
	if dir == "" {
		t.Skip("set IDUPI_SPRITE_PREVIEW to a directory to dump previews")
	}
	if err := os.MkdirAll(dir, 0o755); err != nil {
		t.Fatal(err)
	}
	states := map[string]bubbleOptions{
		"bubble.png":           {Shadow: true},
		"bubble-hover.png":     {Shadow: true, Hover: true},
		"bubble-unread.png":    {Shadow: true, Unread: 7},
		"bubble-offline.png":   {Shadow: true, Status: serverOffline},
		"bubble-uploading.png": {Shadow: true, Flash: flashUploading},
	}
	for name, opts := range states {
		const size = 240
		writePNG(t, dir+"/"+name, size, renderBubble(size, opts))
	}
	writePNG(t, dir+"/icon.png", 64, renderIcon(64))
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
	controlling := renderBubble(size, bubbleOptions{Controlling: true})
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
