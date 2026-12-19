package main

import "testing"

func TestDownscaleBGRAtoRGBAIdentity(t *testing.T) {
	src := []byte{
		10, 20, 30, 99, 40, 50, 60, 99, // BGRA x2
		70, 80, 90, 99, 100, 110, 120, 99,
	}
	dst := make([]byte, 16)
	downscaleBGRAtoRGBA(dst, src, 2, 2, 2, 2)
	want := []byte{
		30, 20, 10, 255, 60, 50, 40, 255,
		90, 80, 70, 255, 120, 110, 100, 255,
	}
	for i := range want {
		if dst[i] != want[i] {
			t.Fatalf("byte %d = %d, want %d (dst=%v)", i, dst[i], want[i], dst)
		}
	}
}

func TestDownscaleBGRAtoRGBAverages(t *testing.T) {
	// 2x2 -> 1x1 averages all four pixels (BGRA reds 30,60,90,120 -> 75).
	src := []byte{
		10, 20, 30, 0, 40, 50, 60, 0,
		70, 80, 90, 0, 100, 110, 120, 0,
	}
	dst := make([]byte, 4)
	downscaleBGRAtoRGBA(dst, src, 2, 2, 1, 1)
	if dst[0] != 75 || dst[1] != 65 || dst[2] != 55 || dst[3] != 255 {
		t.Fatalf("average = %v, want [75 65 55 255]", dst)
	}
}

func TestDownscaleBGRAHandlesFractionalScale(t *testing.T) {
	// 3x1 -> 2x1: first dst covers [0,1.5) = px0*2/3 + px1*1/3 (reds 0,90 -> 30);
	// second covers [1.5,3) = px1*1/3 + px2*2/3 (90,180 -> 150).
	src := []byte{0, 0, 0, 0, 0, 0, 90, 0, 0, 0, 180, 0}
	dst := make([]byte, 8)
	downscaleBGRAtoRGBA(dst, src, 3, 1, 2, 1)
	if dst[0] != 30 || dst[4] != 150 {
		t.Fatalf("fractional = %v, want reds 30 and 150", dst)
	}
}
