//go:build windows

package main

import "testing"

// MonitorFromPoint takes its POINT by value; on the 64-bit ABI that is x in
// the low word and y in the high word. A pointer here made the bubble snap
// back to the primary monitor after being dragged onto a secondary one.
func TestPackedPointArg(t *testing.T) {
	cases := []struct {
		pt   point32
		want uintptr
	}{
		{point32{X: 0, Y: 0}, 0},
		{point32{X: 100, Y: 50}, 100 | uintptr(50)<<32},
		{point32{X: -1920, Y: 0}, uintptr(uint32(0xFFFFF880))},
		{point32{X: -30, Y: 292}, uintptr(uint32(0xFFFFFFE2)) | uintptr(292)<<32},
	}
	for _, tc := range cases {
		if got := packedPointArg(tc.pt); got != tc.want {
			t.Errorf("packedPointArg(%+v) = %#x, want %#x", tc.pt, got, tc.want)
		}
	}
}
