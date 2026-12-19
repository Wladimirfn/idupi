package main

import (
	"math"
	"runtime"
	"sync"
)

// downscaleBGRAtoRGBA converts a BGRA frame to RGBA while area-averaging it
// down to the target size in a single pass. It replaces the GDI HALFTONE
// StretchBlt the scaled capture path used before: grabbing natively through
// DXGI (~5ms) plus this (~2-4ms parallel) beats StretchBlt's ~30ms at
// 1280x720 by a wide margin, which is what capped the remote stream near
// 20fps regardless of link speed.
//
// Each destination pixel averages the source rectangle it covers, with
// fractional edge weights. Works for any scale (upscale degenerates to the
// nearest covered taps). Alpha is forced opaque, matching BGRAToRGBAInto.
func downscaleBGRAtoRGBA(dst, src []byte, srcW, srcH, dstW, dstH int) {
	if srcW <= 0 || srcH <= 0 || dstW <= 0 || dstH <= 0 {
		return
	}
	if len(src) < srcW*srcH*4 || len(dst) < dstW*dstH*4 {
		return
	}
	type span struct {
		start   int
		weights []float32
	}
	xSpans := make([]span, dstW)
	for dx := 0; dx < dstW; dx++ {
		fx0 := float64(dx) * float64(srcW) / float64(dstW)
		fx1 := float64(dx+1) * float64(srcW) / float64(dstW)
		sx0 := int(math.Floor(fx0))
		if sx0 < 0 {
			sx0 = 0
		}
		sx1 := int(math.Ceil(fx1 - 1e-9))
		if sx1 > srcW {
			sx1 = srcW
		}
		if sx1 <= sx0 {
			sx0 = int(math.Min(float64(srcW-1), fx0))
			sx1 = sx0 + 1
		}
		weights := make([]float32, sx1-sx0)
		total := fx1 - fx0
		for sx := sx0; sx < sx1; sx++ {
			lo := math.Max(fx0, float64(sx))
			hi := math.Min(fx1, float64(sx)+1)
			weights[sx-sx0] = float32((hi - lo) / total)
		}
		xSpans[dx] = span{start: sx0, weights: weights}
	}

	workers := runtime.GOMAXPROCS(0)
	if workers > 8 {
		workers = 8
	}
	if workers > dstH {
		workers = dstH
	}
	if workers < 1 {
		workers = 1
	}
	rowsPerWorker := (dstH + workers - 1) / workers
	var wg sync.WaitGroup
	for w := 0; w < workers; w++ {
		y0 := w * rowsPerWorker
		y1 := y0 + rowsPerWorker
		if y1 > dstH {
			y1 = dstH
		}
		if y0 >= y1 {
			continue
		}
		wg.Add(1)
		go func(y0, y1 int) {
			defer wg.Done()
			for dy := y0; dy < y1; dy++ {
				fy0 := float64(dy) * float64(srcH) / float64(dstH)
				fy1 := float64(dy+1) * float64(srcH) / float64(dstH)
				sy0 := int(math.Floor(fy0))
				if sy0 < 0 {
					sy0 = 0
				}
				sy1 := int(math.Ceil(fy1 - 1e-9))
				if sy1 > srcH {
					sy1 = srcH
				}
				if sy1 <= sy0 {
					sy0 = int(math.Min(float64(srcH-1), fy0))
					sy1 = sy0 + 1
				}
				yTotal := fy1 - fy0
				type yWeight struct {
					sy int
					w  float32
				}
				yWeights := make([]yWeight, 0, sy1-sy0)
				for sy := sy0; sy < sy1; sy++ {
					lo := math.Max(fy0, float64(sy))
					hi := math.Min(fy1, float64(sy)+1)
					yWeights = append(yWeights, yWeight{sy: sy, w: float32((hi - lo) / yTotal)})
				}
				dstRow := dst[dy*dstW*4 : (dy+1)*dstW*4]
				for dx := 0; dx < dstW; dx++ {
					xs := xSpans[dx]
					var r, g, b float64
					for _, yw := range yWeights {
						srcRow := src[yw.sy*srcW*4 : (yw.sy+1)*srcW*4]
						accR, accG, accB := 0.0, 0.0, 0.0
						for i, wx := range xs.weights {
							off := (xs.start + i) * 4
							accB += float64(srcRow[off+0]) * float64(wx)
							accG += float64(srcRow[off+1]) * float64(wx)
							accR += float64(srcRow[off+2]) * float64(wx)
						}
						r += accR * float64(yw.w)
						g += accG * float64(yw.w)
						b += accB * float64(yw.w)
					}
					off := dx * 4
					dstRow[off+0] = clampByte(r + 0.5)
					dstRow[off+1] = clampByte(g + 0.5)
					dstRow[off+2] = clampByte(b + 0.5)
					dstRow[off+3] = 0xFF
				}
			}
		}(y0, y1)
	}
	wg.Wait()
}

func clampByte(v float64) byte {
	if v < 0 {
		return 0
	}
	if v > 255 {
		return 255
	}
	return byte(v)
}
