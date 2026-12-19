package main

import (
	"errors"
	"runtime"
	"sync"
)

// BGRAToRGBA converts a GDI DIB buffer (BGRA byte order) to Go's RGBA image
// layout with alpha forced opaque. It returns a new slice so the capture
// buffer can be reused by the next frame without aliasing surprises.
// A misaligned source yields nil; callers pass DIB-sized buffers, so that is
// an upstream programming error surfaced by the capture path's error return.
func BGRAToRGBA(src []byte) []byte {
	out, _ := safeConvert(src)
	return out
}

var errBadDestination = errors.New("destination length differs from the source")

// BGRAToRGBAInto converts straight into dst (same length as src), so the
// capture path fills the image it will encode without an intermediate 8MB
// buffer and a second copy. The source is left untouched. Large frames run
// in parallel row bands: a 1080p swap is ~8M byte moves the cache streams
// happily across cores.
func BGRAToRGBAInto(dst, src []byte) error {
	if len(src)%4 != 0 {
		return errNotPixelAligned
	}
	if len(dst) != len(src) {
		return errBadDestination
	}
	convertRange := func(lo, hi int) {
		for i := lo; i < hi; i += 4 {
			dst[i+0] = src[i+2]
			dst[i+1] = src[i+1]
			dst[i+2] = src[i+0]
			dst[i+3] = 0xFF
		}
	}
	if len(src) < 256*1024 {
		convertRange(0, len(src))
		return nil
	}
	workers := runtime.GOMAXPROCS(0)
	if workers > 8 {
		workers = 8
	}
	chunk := (len(src)/4 + workers - 1) / workers * 4
	var wg sync.WaitGroup
	for lo := 0; lo < len(src); lo += chunk {
		hi := lo + chunk
		if hi > len(src) {
			hi = len(src)
		}
		wg.Add(1)
		go func(lo, hi int) {
			defer wg.Done()
			convertRange(lo, hi)
		}(lo, hi)
	}
	wg.Wait()
	return nil
}

var errNotPixelAligned = errors.New("buffer length is not a multiple of 4 bytes")

func safeConvert(src []byte) ([]byte, error) {
	if len(src)%4 != 0 {
		return nil, errNotPixelAligned
	}
	out := make([]byte, len(src))
	if err := BGRAToRGBAInto(out, src); err != nil {
		return nil, err
	}
	return out, nil
}
