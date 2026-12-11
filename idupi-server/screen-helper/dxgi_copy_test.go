package main

import "testing"

func TestCopyPitchedDropsTheRowPadding(t *testing.T) {
	// 2x2 pixels, rows padded to 12 bytes (8 of data + 4 of padding).
	src := []byte{
		1, 2, 3, 4, 5, 6, 7, 8, 0xEE, 0xEE, 0xEE, 0xEE,
		9, 10, 11, 12, 13, 14, 15, 16, 0xEE, 0xEE, 0xEE, 0xEE,
	}
	dst := make([]byte, 16)
	if err := copyPitched(dst, src, 2, 2, 12); err != nil {
		t.Fatal(err)
	}
	for i := 0; i < 16; i++ {
		if dst[i] != byte(i+1) {
			t.Fatalf("dst[%d] = %d, want %d (padding leaked: %v)", i, dst[i], i+1, dst)
		}
	}
}

func TestCopyPitchedAcceptsAnUnpaddedLastRow(t *testing.T) {
	// The last row of a mapped texture need not carry its padding.
	src := make([]byte, 12+8)
	dst := make([]byte, 16)
	if err := copyPitched(dst, src, 2, 2, 12); err != nil {
		t.Fatalf("a source ending right after the last pixel is valid: %v", err)
	}
}

func TestCopyPitchedRejectsBadGeometry(t *testing.T) {
	if err := copyPitched(make([]byte, 16), make([]byte, 100), 2, 2, 4); err == nil {
		t.Fatal("a pitch smaller than a row must be an error")
	}
	if err := copyPitched(make([]byte, 15), make([]byte, 100), 2, 2, 8); err == nil {
		t.Fatal("a destination of the wrong size must be an error")
	}
	if err := copyPitched(make([]byte, 16), make([]byte, 10), 2, 2, 8); err == nil {
		t.Fatal("a source that is too short must be an error")
	}
	if err := copyPitched(nil, nil, 0, 0, 0); err == nil {
		t.Fatal("an empty geometry must be an error")
	}
}
