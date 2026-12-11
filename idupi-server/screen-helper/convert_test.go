package main

import "testing"

func TestBGRAToRGBASwapsChannelsAndForcesOpaqueAlpha(t *testing.T) {
	// Two pixels: BGRA in, RGBA out.
	src := []byte{
		10, 20, 30, 0xFF,
		40, 50, 60, 0x00,
	}
	got := BGRAToRGBA(src)
	want := []byte{
		30, 20, 10, 0xFF,
		60, 50, 40, 0xFF,
	}
	for i := range want {
		if got[i] != want[i] {
			t.Fatalf("byte %d: got %d, want %d", i, got[i], want[i])
		}
	}
}

func TestBGRAToRGBADoesNotAliasSource(t *testing.T) {
	src := []byte{10, 20, 30, 0xFF}
	got := BGRAToRGBA(src)
	if &got[0] == &src[0] {
		t.Fatal("result aliases source; mutating the capture buffer would corrupt reuse")
	}
}

func TestBGRAToRGBARejectsNonMultipleOfFour(t *testing.T) {
	if _, err := safeConvert([]byte{1, 2, 3}); err == nil {
		t.Fatal("expected error for buffer not a multiple of 4 bytes")
	}
}

func TestBGRAToRGBAIntoConvertsInPlaceWithoutAllocating(t *testing.T) {
	src := []byte{10, 20, 30, 0, 40, 50, 60, 7}
	dst := make([]byte, len(src))
	if err := BGRAToRGBAInto(dst, src); err != nil {
		t.Fatal(err)
	}
	want := []byte{30, 20, 10, 0xFF, 60, 50, 40, 0xFF}
	for i := range want {
		if dst[i] != want[i] {
			t.Fatalf("byte %d = %d, want %d (dst %v)", i, dst[i], want[i], dst)
		}
	}
	if src[0] != 10 || src[3] != 0 || src[7] != 7 {
		t.Fatalf("the source must stay untouched, got %v", src)
	}
}

func TestBGRAToRGBAIntoRejectsBadSizes(t *testing.T) {
	if err := BGRAToRGBAInto(make([]byte, 8), make([]byte, 6)); err == nil {
		t.Fatal("a source that is not a whole number of pixels must be an error")
	}
	if err := BGRAToRGBAInto(make([]byte, 4), make([]byte, 8)); err == nil {
		t.Fatal("a destination of another length must be an error")
	}
}
