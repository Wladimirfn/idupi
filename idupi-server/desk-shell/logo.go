package main

import (
	"bytes"
	_ "embed"
	"fmt"
	"image"
	"image/png"
	"math"
	"sync"
)

// The IDUPI mark drawn inside the bubble, exactly like the phone
// (PhoneBubbleOverlay shows R.drawable.idupi_mark as an ImageView over the
// liquid). The PNG is the same asset, embedded so the shipped exe never depends
// on a file next to it.
//
//go:embed assets/idupi_mark.png
var idupiMarkPNG []byte

// bubbleMarkAlpha is BubbleGlassStyle.MARK_ALPHA: the phone tints its mark at
// 0.85 so the glass reads through it. The source PNG is pure white with alpha,
// which is exactly the dark-theme tint the phone uses.
const bubbleMarkAlpha = 0.85

var (
	markOnce sync.Once
	markSrc  *image.NRGBA
	markErr  error

	markMaskCache sync.Map // int -> []float32
)

// decodeMark decodes the embedded PNG once; every later call reuses it.
func decodeMark() (*image.NRGBA, error) {
	markOnce.Do(func() {
		img, err := png.Decode(bytes.NewReader(idupiMarkPNG))
		if err != nil {
			markErr = fmt.Errorf("marca IDUPI: %w", err)
			return
		}
		b := img.Bounds()
		src := image.NewNRGBA(image.Rect(0, 0, b.Dx(), b.Dy()))
		for y := 0; y < b.Dy(); y++ {
			for x := 0; x < b.Dx(); x++ {
				src.Set(x, y, img.At(b.Min.X+x, b.Min.Y+y))
			}
		}
		markSrc = src
	})
	return markSrc, markErr
}

// markMaskFor returns the mark's coverage (0..bubbleMarkAlpha) already scaled to
// a size x size box, or nil when the asset cannot be decoded. The box keeps the
// PNG's aspect ratio and centres it, like ImageView FIT_CENTER on the phone; the
// reduction is a box average over every source pixel that lands in a destination
// pixel, so a 6:1 downscale stays crisp instead of aliasing.
func markMaskFor(size int) []float32 {
	if size <= 0 {
		return nil
	}
	if cached, ok := markMaskCache.Load(size); ok {
		return cached.([]float32)
	}
	src, err := decodeMark()
	if err != nil {
		return nil
	}
	mask := scaleMarkMask(src, size)
	markMaskCache.Store(size, mask)
	return mask
}

func scaleMarkMask(src *image.NRGBA, size int) []float32 {
	if src == nil || size <= 0 {
		return nil
	}
	b := src.Bounds()
	sw, sh := float64(b.Dx()), float64(b.Dy())
	if sw <= 0 || sh <= 0 {
		return nil
	}
	fit := math.Min(float64(size)/sw, float64(size)/sh)
	drawnW, drawnH := sw*fit, sh*fit
	offsetX, offsetY := (float64(size)-drawnW)/2, (float64(size)-drawnH)/2
	mask := make([]float32, size*size)
	for y := 0; y < size; y++ {
		y0 := math.Max(float64(y), offsetY)
		y1 := math.Min(float64(y+1), offsetY+drawnH)
		if y1 <= y0 {
			continue
		}
		for x := 0; x < size; x++ {
			x0 := math.Max(float64(x), offsetX)
			x1 := math.Min(float64(x+1), offsetX+drawnW)
			if x1 <= x0 {
				continue
			}
			sx0, sx1 := (x0-offsetX)/fit, (x1-offsetX)/fit
			sy0, sy1 := (y0-offsetY)/fit, (y1-offsetY)/fit
			total, area := 0.0, 0.0
			for sy := int(math.Floor(sy0)); sy < int(math.Ceil(sy1)); sy++ {
				if sy < 0 || sy >= b.Dy() {
					continue
				}
				wy := math.Min(sy1, float64(sy+1)) - math.Max(sy0, float64(sy))
				if wy <= 0 {
					continue
				}
				for sx := int(math.Floor(sx0)); sx < int(math.Ceil(sx1)); sx++ {
					if sx < 0 || sx >= b.Dx() {
						continue
					}
					wx := math.Min(sx1, float64(sx+1)) - math.Max(sx0, float64(sx))
					if wx <= 0 {
						continue
					}
					alpha := float64(src.Pix[sy*src.Stride+sx*4+3]) / 255
					total += alpha * wx * wy
					area += wx * wy
				}
			}
			if area > 0 {
				mask[y*size+x] = float32(total/area) * bubbleMarkAlpha
			}
		}
	}
	return mask
}
