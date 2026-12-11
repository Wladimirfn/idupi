//go:build windows

package main

import (
	"bytes"
	"sync"
	"testing"
	"time"
)

// The real helper opts into per-monitor DPI awareness in main(); without it
// DuplicateOutput answers E_INVALIDARG on a scaled desktop, so the tests that
// touch the real screen must do the same (once: the setting is per process).
var dpiOnce sync.Once

func primaryMonitor(t testing.TB) Monitor {
	t.Helper()
	dpiOnce.Do(enableDPIAwareness)
	ms, err := enumerateMonitors()
	if err != nil || len(ms) == 0 {
		t.Skip("no monitors in this session")
	}
	return ms[0]
}

// resetDXGI gives each test a clean duplication and restores the globals.
func resetDXGI(t testing.TB) {
	t.Helper()
	closeIt := func() {
		if dxgiCurrent != nil {
			dxgiCurrent.close()
			dxgiCurrent = nil
		}
		dxgiRetryAt = time.Time{}
		dxgiOff = false
	}
	closeIt()
	t.Cleanup(closeIt)
}

// A real-desktop check (skipped where there is no GPU session): Desktop
// Duplication and GDI must see the same screen. The desktop can move between
// the two grabs (a clock, a caret), so the comparison is per 64px tile and
// tolerant, not byte-exact.
func TestDXGIAndGDISeeTheSameDesktop(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	w, h := int(m.Width), int(m.Height)

	viaDXGI, err := captureRGBA(m, w, h)
	if err != nil {
		t.Fatal(err)
	}
	if dxgiCurrent == nil {
		t.Skip("DXGI duplication is not available in this session; GDI carried the capture")
	}

	dxgiOff = true
	viaGDI, err := captureRGBA(m, w, h)
	dxgiOff = false
	if err != nil {
		t.Fatal(err)
	}

	total := TileCount(w, h, 64)
	same := 0
	for i := 0; i < total; i++ {
		r := TileRect(i, w, h, 64)
		if !regionDiffers(viaDXGI.Pix, viaGDI.Pix, w, r) {
			same++
		}
	}
	if ratio := float64(same) / float64(total); ratio < 0.85 {
		t.Fatalf("only %.0f%% of tiles match between DXGI and GDI, want at least 85%%", ratio*100)
	}
	if !bytes.Equal(viaDXGI.Pix[3:4], []byte{0xFF}) {
		t.Fatalf("alpha must be opaque, got %d", viaDXGI.Pix[3])
	}
}

func TestACaptureStillWorksWhileDXGIIsBackingOff(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	dxgiRetryAt = time.Now().Add(time.Hour)
	img, err := captureRGBA(m, int(m.Width), int(m.Height))
	if err != nil {
		t.Fatalf("GDI must carry the capture while DXGI backs off: %v", err)
	}
	if img.Bounds().Dx() != int(m.Width) || img.Bounds().Dy() != int(m.Height) {
		t.Fatalf("got %v, want %dx%d", img.Bounds(), m.Width, m.Height)
	}
	if dxgiCurrent != nil {
		t.Fatal("DXGI must not start while it is backing off")
	}
}

func TestADownscaledCaptureNeverUsesDXGI(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	img, err := captureRGBA(m, int(m.Width)/2, int(m.Height)/2)
	if err != nil {
		t.Fatal(err)
	}
	if img.Bounds().Dx() != int(m.Width)/2 {
		t.Fatalf("unexpected size %v", img.Bounds())
	}
	if dxgiCurrent != nil {
		t.Fatal("a resized capture keeps GDI's HALFTONE scaling, DXGI must stay out of it")
	}
}

func benchCaptureNative(b *testing.B, gdi bool) {
	resetDXGI(b)
	m := primaryMonitor(b)
	dxgiOff = gdi
	for i := 0; i < b.N; i++ {
		if _, err := captureRGBA(m, int(m.Width), int(m.Height)); err != nil {
			b.Fatal(err)
		}
	}
}

func BenchmarkCaptureNativeDXGI(b *testing.B) { benchCaptureNative(b, false) }
func BenchmarkCaptureNativeGDI(b *testing.B)  { benchCaptureNative(b, true) }
