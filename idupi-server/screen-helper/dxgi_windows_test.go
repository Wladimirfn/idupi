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
		for key, st := range dxgiStates {
			st.close()
			delete(dxgiStates, key)
		}
		for key := range dxgiRetryAt {
			delete(dxgiRetryAt, key)
		}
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
	if len(dxgiStates) == 0 {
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
	dxgiRetryAt[rectOf(m)] = time.Now().Add(time.Hour)
	img, err := captureRGBA(m, int(m.Width), int(m.Height))
	if err != nil {
		t.Fatalf("GDI must carry the capture while DXGI backs off: %v", err)
	}
	if img.Bounds().Dx() != int(m.Width) || img.Bounds().Dy() != int(m.Height) {
		t.Fatalf("got %v, want %dx%d", img.Bounds(), m.Width, m.Height)
	}
	if len(dxgiStates) != 0 {
		t.Fatal("DXGI must not start while it is backing off")
	}
}

// Scaled captures used to take GDI HALFTONE StretchBlt (~30ms/frame at
// 720p, the old stream-speed ceiling). They now grab natively via DXGI and
// downscale in Go (area average), so a duplication must exist after one.
func TestADownscaledCaptureGrabsDXGINativeThenScales(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	img, err := captureRGBA(m, int(m.Width)/2, int(m.Height)/2)
	if err != nil {
		t.Fatal(err)
	}
	if img.Bounds().Dx() != int(m.Width)/2 {
		t.Fatalf("unexpected size %v", img.Bounds())
	}
	if len(dxgiStates) == 0 {
		t.Fatal("a resized capture must grab natively via DXGI and downscale in Go")
	}
	// Pixels must be real content, not a blank frame.
	nonZero := 0
	for i := 3; i < len(img.Pix); i += 4 {
		if img.Pix[i] != 0 {
			nonZero++
		}
	}
	if nonZero == 0 {
		t.Fatal("downscaled capture is blank")
	}
}

func TestADownscaledCaptureFallsBackToGDIDuringDXGIBackoff(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	dxgiRetryAt[rectOf(m)] = time.Now().Add(time.Hour)
	img, err := captureRGBA(m, int(m.Width)/2, int(m.Height)/2)
	if err != nil {
		t.Fatalf("GDI must carry the scaled capture while DXGI backs off: %v", err)
	}
	if img.Bounds().Dx() != int(m.Width)/2 {
		t.Fatalf("unexpected size %v", img.Bounds())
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

// The stream may serve one monitor while the agent screenshots another (or a
// sub-rectangle starting at a monitor's origin): each rectangle gets its own
// duplication, and a request that does not match any output must not tear
// down the live one nor put the healthy monitor into backoff.
func TestEachMonitorKeepsItsOwnDuplication(t *testing.T) {
	resetDXGI(t)
	dpiOnce.Do(enableDPIAwareness)
	ms, err := enumerateMonitors()
	if err != nil || len(ms) < 2 {
		t.Skip("needs two monitors")
	}
	for round := 0; round < 2; round++ {
		for _, m := range ms[:2] {
			if _, err := captureRGBA(m, int(m.Width), int(m.Height)); err != nil {
				t.Fatal(err)
			}
		}
	}
	if len(dxgiStates) == 0 {
		t.Skip("DXGI duplication is not available in this session")
	}
	if len(dxgiStates) != 2 {
		t.Fatalf("alternating two monitors must keep two live duplications, got %d", len(dxgiStates))
	}
}

func TestAnOriginOnlyRectDoesNotDisturbTheLiveDuplication(t *testing.T) {
	resetDXGI(t)
	m := primaryMonitor(t)
	w, h := int(m.Width), int(m.Height)
	if _, err := captureRGBA(m, w, h); err != nil {
		t.Fatal(err)
	}
	if len(dxgiStates) == 0 {
		t.Skip("DXGI duplication is not available in this session")
	}
	half := Monitor{Name: "desktop", X: m.X, Y: m.Y, Width: m.Width / 2, Height: m.Height / 2}
	if _, err := captureRGBA(half, int(half.Width), int(half.Height)); err != nil {
		t.Fatalf("a rectangle that is not an output must still capture through GDI: %v", err)
	}
	if st := dxgiStates[rectOf(m)]; st == nil {
		t.Fatal("the monitor's own duplication must survive an unrelated request")
	}
	if !dxgiRetryAt[rectOf(m)].IsZero() {
		t.Fatal("the monitor must not be put in backoff by another rectangle's failure")
	}
}
