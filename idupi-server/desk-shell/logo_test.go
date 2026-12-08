package main

import (
	"testing"
)

func TestEmbeddedMarkDecodesOnce(t *testing.T) {
	first, err := decodeMark()
	if err != nil {
		t.Fatalf("decodeMark: %v", err)
	}
	if first == nil || first.Bounds().Dx() != 179 || first.Bounds().Dy() != 192 {
		t.Fatalf("mark bounds = %v", first.Bounds())
	}
	second, err := decodeMark()
	if err != nil {
		t.Fatalf("decodeMark again: %v", err)
	}
	if first != second {
		t.Error("the embedded mark was decoded more than once")
	}
}

func TestMarkMaskKeepsTheAspectRatioAndHasCoverage(t *testing.T) {
	const size = 30
	mask := markMaskFor(size)
	if len(mask) != size*size {
		t.Fatalf("mask len = %d, want %d", len(mask), size*size)
	}
	// FIT_CENTER on a 179x192 source leaves a ~1 px transparent column on each
	// side of a 30 px box.
	for y := 0; y < size; y++ {
		if mask[y*size] != 0 || mask[y*size+size-1] != 0 {
			t.Fatalf("row %d has ink in the side margins", y)
		}
	}
	covered, maxA := 0, float32(0)
	for _, v := range mask {
		if v > 0.05 {
			covered++
		}
		if v > maxA {
			maxA = v
		}
	}
	if covered < size*size/5 {
		t.Errorf("only %d of %d mask pixels carry ink", covered, size*size)
	}
	if maxA > bubbleMarkAlpha+0.001 || maxA < 0.6 {
		t.Errorf("mask max = %v, want close to %v", maxA, bubbleMarkAlpha)
	}
	if mask[(size/2)*size+size/2] <= 0 {
		t.Error("the mark's centre is empty")
	}
}

func TestMarkMaskScalesWithTheBox(t *testing.T) {
	small := sumMask(markMaskFor(30))
	large := sumMask(markMaskFor(60))
	if small <= 0 || large <= 0 {
		t.Fatalf("empty masks: %v %v", small, large)
	}
	// Twice the side is four times the area; the total ink follows closely.
	ratio := large / small
	if ratio < 3.6 || ratio > 4.4 {
		t.Errorf("ink ratio 60/30 = %v, want about 4", ratio)
	}
	if &markMaskFor(30)[0] != &markMaskFor(30)[0] {
		t.Error("the mask was not cached per size")
	}
}

func TestMarkMaskSurvivesUpscale(t *testing.T) {
	mask := markMaskFor(240)
	if len(mask) != 240*240 {
		t.Fatalf("upscaled mask len = %d", len(mask))
	}
	if sumMask(mask) <= 0 || sumMask(mask) < sumMask(markMaskFor(120))*3 {
		t.Error("upscaled mask lost its ink")
	}
}

func sumMask(mask []float32) float64 {
	total := 0.0
	for _, v := range mask {
		total += float64(v)
	}
	return total
}
