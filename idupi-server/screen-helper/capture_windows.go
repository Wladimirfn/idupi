//go:build windows

package main

import (
	"bytes"
	"fmt"
	"image"
	"image/jpeg"
	"sync"
	"unsafe"
)

// captureJPEG captures the monitor rect scaled to the target size and
// encodes it as ONE JPEG at the requested quality -- the legacy path, still
// used anywhere a full frame is wanted without tile bookkeeping.
func captureJPEG(m Monitor, targetW, targetH, quality int) ([]byte, error) {
	img, err := captureRGBA(m, targetW, targetH)
	if err != nil {
		return nil, err
	}
	var buf bytes.Buffer
	if err := jpeg.Encode(&buf, img, &jpeg.Options{Quality: quality}); err != nil {
		return nil, fmt.Errorf("jpeg encode failed: %v", err)
	}
	return buf.Bytes(), nil
}

// captureRGBA captures the monitor rect scaled to the target size in a
// single StretchBlt (HALFTONE, so downscaling averages instead of dropping
// pixels) and returns top-down RGBA pixels. Scaling at capture time shrinks
// the BGRA read, the conversion and every later encode together — never
// touch more pixels than the receiver displays.
// nativeGrabCache holds one reusable native-size DIB for scaled DXGI
// captures. The dispatch loop is sequential, but the mutex keeps it honest
// if commands ever run concurrently (screenshots share the same path).
var nativeGrabCache struct {
	sync.Mutex
	dc   uintptr
	bmp  uintptr
	bits []byte
	w    int32
	h    int32
}

// captureScaledDXGI grabs the monitor at native size through Desktop
// Duplication and downscales in Go. Measured on this class of hardware:
// ~5ms native grab + ~2-4ms scale, versus ~30ms for a GDI HALFTONE
// StretchBlt from the full native rect — the old scaled path capped the
// whole remote stream near 20fps no matter the link. Falls back (ok=false)
// when DXGI cannot grab, leaving the GDI path in charge.
func captureScaledDXGI(m Monitor, tw, th int) (*image.RGBA, bool) {
	nativeGrabCache.Lock()
	defer nativeGrabCache.Unlock()
	if nativeGrabCache.bmp == 0 || nativeGrabCache.w != int32(m.Width) || nativeGrabCache.h != int32(m.Height) {
		if nativeGrabCache.bmp != 0 {
			procDeleteObject.Call(nativeGrabCache.bmp)
			procDeleteDC.Call(nativeGrabCache.dc)
			nativeGrabCache.bmp = 0
			nativeGrabCache.dc = 0
			nativeGrabCache.bits = nil
		}
		screenDC, _, _ := procGetDC.Call(0)
		if screenDC == 0 {
			return nil, false
		}
		defer procReleaseDC.Call(0, screenDC)
		memDC, _, _ := procCreateCompatibleDC.Call(screenDC)
		if memDC == 0 {
			return nil, false
		}
		var bi bitmapInfo
		bi.Header.BiSize = uint32(unsafe.Sizeof(bi.Header))
		bi.Header.BiWidth = int32(m.Width)
		bi.Header.BiHeight = -int32(m.Height)
		bi.Header.BiPlanes = 1
		bi.Header.BiBitCount = 32
		var bits unsafe.Pointer
		bmp, _, _ := procCreateDIBSection.Call(memDC, uintptr(unsafe.Pointer(&bi)), 0, uintptr(unsafe.Pointer(&bits)), 0, 0)
		if bmp == 0 || bits == nil {
			procDeleteDC.Call(memDC)
			return nil, false
		}
		procSelectObject.Call(memDC, bmp)
		nativeGrabCache.dc = memDC
		nativeGrabCache.bmp = bmp
		nativeGrabCache.bits = unsafe.Slice((*byte)(bits), uintptr(m.Width)*uintptr(m.Height)*4)
		nativeGrabCache.w = int32(m.Width)
		nativeGrabCache.h = int32(m.Height)
	}
	if err := dxgiGrab(m, nativeGrabCache.bits); err != nil {
		return nil, false
	}
	drawCursor(nativeGrabCache.dc, m, int(m.Width), int(m.Height))
	img := image.NewRGBA(image.Rect(0, 0, tw, th))
	downscaleBGRAtoRGBA(img.Pix, nativeGrabCache.bits, int(m.Width), int(m.Height), tw, th)
	return img, true
}

func captureRGBA(m Monitor, targetW, targetH int) (*image.RGBA, error) {
	// Scaled captures (the remote stream's normal case) take the DXGI +
	// in-Go downscale path; only a DXGI failure falls back to GDI below.
	if (int32(targetW) != m.Width || int32(targetH) != m.Height) && targetW > 0 && targetH > 0 {
		if img, ok := captureScaledDXGI(m, targetW, targetH); ok {
			return img, nil
		}
	}
	screenDC, _, _ := procGetDC.Call(0)
	if screenDC == 0 {
		return nil, fmt.Errorf("GetDC failed")
	}
	defer procReleaseDC.Call(0, screenDC)

	memDC, _, _ := procCreateCompatibleDC.Call(screenDC)
	if memDC == 0 {
		return nil, fmt.Errorf("CreateCompatibleDC failed")
	}
	defer procDeleteDC.Call(memDC)

	tw, th := int32(targetW), int32(targetH)
	var bi bitmapInfo
	bi.Header.BiSize = uint32(unsafe.Sizeof(bi.Header))
	bi.Header.BiWidth = tw
	bi.Header.BiHeight = -th // negative = top-down rows
	bi.Header.BiPlanes = 1
	bi.Header.BiBitCount = 32

	var bits unsafe.Pointer
	hBitmap, _, _ := procCreateDIBSection.Call(
		memDC, uintptr(unsafe.Pointer(&bi)), 0,
		uintptr(unsafe.Pointer(&bits)), 0, 0)
	if hBitmap == 0 || bits == nil {
		return nil, fmt.Errorf("CreateDIBSection failed")
	}

	old, _, _ := procSelectObject.Call(memDC, hBitmap)
	defer func() {
		procSelectObject.Call(memDC, old)
		procDeleteObject.Call(hBitmap)
	}()

	pix := unsafe.Slice((*byte)(bits), uintptr(tw)*uintptr(th)*4)

	// Native-size captures try Desktop Duplication first (a few ms instead of
	// GDI's ~25); anything else, or any DXGI failure, takes the GDI path.
	viaDXGI := tw == m.Width && th == m.Height && dxgiGrab(m, pix) == nil
	if !viaDXGI {
		// HALFTONE wants SetBrushOrgEx afterwards or stretched output can show
		// brush-alignment artifacts on some drivers.
		procSetStretchBltMode.Call(memDC, halftoneMode)
		procSetBrushOrgEx.Call(memDC, 0, 0, 0)

		if r, _, err := procStretchBlt.Call(
			memDC, 0, 0, uintptr(tw), uintptr(th),
			screenDC, uintptr(m.X), uintptr(m.Y), uintptr(m.Width), uintptr(m.Height),
			srcCopy); r == 0 {
			return nil, fmt.Errorf("StretchBlt failed: %v", err)
		}
	}
	drawCursor(memDC, m, int(tw), int(th)) // composite the pointer Windows never blits

	img := image.NewRGBA(image.Rect(0, 0, int(tw), int(th)))
	if err := BGRAToRGBAInto(img.Pix, pix); err != nil {
		return nil, err
	}

	return img, nil
}
