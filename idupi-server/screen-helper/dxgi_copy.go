package main

import "fmt"

// copyPitched copies a w x h BGRA image whose rows are `pitch` bytes apart in
// src (a mapped GPU texture pads each row) into a tightly packed dst. Pure, so
// the row arithmetic is testable without a GPU.
func copyPitched(dst, src []byte, w, h, pitch int) error {
	row := w * 4
	if w <= 0 || h <= 0 || pitch < row {
		return fmt.Errorf("bad geometry w=%d h=%d pitch=%d", w, h, pitch)
	}
	if len(dst) != row*h {
		return fmt.Errorf("destination is %d bytes, want %d", len(dst), row*h)
	}
	if len(src) < pitch*(h-1)+row {
		return fmt.Errorf("source is %d bytes, want at least %d", len(src), pitch*(h-1)+row)
	}
	for y := 0; y < h; y++ {
		copy(dst[y*row:(y+1)*row], src[y*pitch:y*pitch+row])
	}
	return nil
}
