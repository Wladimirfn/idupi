package com.idupi.app.ui.iducar.model

import com.google.android.filament.Engine
import com.google.android.filament.IndirectLight
import com.google.android.filament.Texture
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A procedural photo-studio environment for the 3D car: a large soft box
 * overhead, a tall strip on each side, two smaller boxes high in front and a
 * dim floor. Car paint and chrome are mostly reflection, so without an
 * environment to reflect they render almost black.
 *
 * The environment is symmetric left/right and front/back, so the turntable
 * sweeps the highlights evenly over the car.
 */
internal object IduCarStudioEnvironment {

    private const val BASE_SIZE = 32
    private const val LEVELS = 6

    fun create(engine: Engine, intensity: Float): IndirectLight {
        val texture = Texture.Builder()
            .width(BASE_SIZE)
            .height(BASE_SIZE)
            .levels(LEVELS)
            .sampler(Texture.Sampler.SAMPLER_CUBEMAP)
            .format(Texture.InternalFormat.R11F_G11F_B10F)
            .build(engine)
        for (level in 0 until LEVELS) {
            val size = max(1, BASE_SIZE shr level)
            val blur = level.toFloat() / (LEVELS - 1)
            val buffer = ByteBuffer.allocateDirect(size * size * 6 * 3 * 4).order(ByteOrder.nativeOrder())
            for (face in 0 until 6) {
                for (row in 0 until size) {
                    for (col in 0 until size) {
                        val dir = faceDirection(face, col, row, size)
                        val rgb = blurredRadiance(dir, blur)
                        buffer.putFloat(rgb[0]).putFloat(rgb[1]).putFloat(rgb[2])
                    }
                }
            }
            buffer.flip()
            texture.setImage(
                engine,
                level,
                0, 0, 0,
                size, size, 6,
                Texture.PixelBufferDescriptor(buffer, Texture.Format.RGB, Texture.Type.FLOAT),
            )
        }
        return IndirectLight.Builder()
            .reflections(texture)
            .irradiance(2, irradianceSh())
            .intensity(intensity)
            .build(engine)
    }

    /** Relative radiance (linear RGB) seen in direction [d] (unit, +Y up). */
    fun radiance(d: FloatArray): FloatArray {
        val x = d[0]
        val y = d[1]
        val z = d[2]
        // Ambient: light grey walls, brighter ceiling, dim floor.
        var v = if (y >= 0f) 0.30f + 0.15f * y else 0.30f + 0.22f * y
        // Overhead soft box.
        v += 2.6f * smoothstep(0.80f, 0.92f, y)
        // Side strips, left and right, from waist to roof height.
        val side = smoothstep(0.86f, 0.94f, abs(x)) * smoothstep(-0.05f, 0.15f, y) *
            (1f - smoothstep(0.55f, 0.75f, y))
        v += 1.7f * side
        // Two smaller boxes high in front and behind, for paint highlights.
        val diag = max(
            dot(x, y, z, 0f, 0.55f, 0.835f),
            dot(x, y, z, 0f, 0.55f, -0.835f),
        )
        v += 1.2f * smoothstep(0.94f, 0.975f, diag)
        // Slightly warm floor, slightly cool ceiling.
        return if (y >= 0f) floatArrayOf(v * 0.97f, v * 0.99f, v) else floatArrayOf(v, v * 0.97f, v * 0.93f)
    }

    /**
     * Pre-blurred radiance for a mip level: rougher surfaces sample lower
     * levels, so each level averages a wider cone around [d].
     */
    private fun blurredRadiance(d: FloatArray, blur: Float): FloatArray {
        if (blur <= 0f) return radiance(d)
        val spread = 1.1f * blur
        val out = floatArrayOf(0f, 0f, 0f)
        var weight = 0f
        val (t, b) = tangents(d)
        for (ring in 0..2) {
            val r = spread * ring / 2f
            val steps = if (ring == 0) 1 else 8
            for (i in 0 until steps) {
                val a = (2.0 * PI * i / steps).toFloat()
                val ox = r * cos(a)
                val oy = r * sin(a)
                val s = normalize(
                    d[0] + t[0] * ox + b[0] * oy,
                    d[1] + t[1] * ox + b[1] * oy,
                    d[2] + t[2] * ox + b[2] * oy,
                )
                val w = 1f / (1f + ring)
                val rgb = radiance(s)
                out[0] += rgb[0] * w
                out[1] += rgb[1] * w
                out[2] += rgb[2] * w
                weight += w
            }
        }
        return floatArrayOf(out[0] / weight, out[1] / weight, out[2] / weight)
    }

    /**
     * Two-band spherical harmonics of the diffuse irradiance, in Filament's
     * layout: cosine-convolved, divided by pi, basis constants folded in, so
     * irradiance(n) = sh0 + sh1 * n.y + sh2 * n.z + sh3 * n.x.
     */
    fun irradianceSh(): FloatArray {
        val c = Array(4) { FloatArray(3) }
        val n = 64
        var total = 0.0
        for (face in 0 until 6) {
            for (row in 0 until n) {
                for (col in 0 until n) {
                    val u = 2f * (col + 0.5f) / n - 1f
                    val v = 2f * (row + 0.5f) / n - 1f
                    val solidAngle = 1f / (1f + u * u + v * v).let { it * sqrt(it) }
                    total += solidAngle
                    val d = faceDirection(face, col, row, n)
                    val rgb = radiance(d)
                    val basis = floatArrayOf(1f, d[1], d[2], d[0])
                    for (k in 0 until 4) {
                        for (ch in 0 until 3) c[k][ch] += rgb[ch] * basis[k] * solidAngle
                    }
                }
            }
        }
        // Normalise the texel solid angles to the full sphere (4 pi).
        val norm = (4.0 * PI / total).toFloat()
        val y0 = 0.282095f
        val y1 = 0.488603f
        val out = FloatArray(12)
        for (ch in 0 until 3) {
            out[ch] = c[0][ch] * norm * y0 * y0
            for (k in 1 until 4) out[k * 3 + ch] = c[k][ch] * norm * y1 * y1 * (2f / 3f)
        }
        return out
    }

    /** OpenGL cubemap convention: faces +X, -X, +Y, -Y, +Z, -Z. */
    fun faceDirection(face: Int, col: Int, row: Int, size: Int): FloatArray {
        val sc = 2f * (col + 0.5f) / size - 1f
        val tc = 2f * (row + 0.5f) / size - 1f
        return when (face) {
            0 -> normalize(1f, -tc, -sc)
            1 -> normalize(-1f, -tc, sc)
            2 -> normalize(sc, 1f, tc)
            3 -> normalize(sc, -1f, -tc)
            4 -> normalize(sc, -tc, 1f)
            else -> normalize(-sc, -tc, -1f)
        }
    }

    private fun tangents(d: FloatArray): Pair<FloatArray, FloatArray> {
        val up = if (abs(d[1]) < 0.99f) floatArrayOf(0f, 1f, 0f) else floatArrayOf(1f, 0f, 0f)
        val t = normalize(
            up[1] * d[2] - up[2] * d[1],
            up[2] * d[0] - up[0] * d[2],
            up[0] * d[1] - up[1] * d[0],
        )
        val b = floatArrayOf(
            d[1] * t[2] - d[2] * t[1],
            d[2] * t[0] - d[0] * t[2],
            d[0] * t[1] - d[1] * t[0],
        )
        return t to b
    }

    private fun normalize(x: Float, y: Float, z: Float): FloatArray {
        val l = sqrt(x * x + y * y + z * z).coerceAtLeast(1e-6f)
        return floatArrayOf(x / l, y / l, z / l)
    }

    private fun dot(x: Float, y: Float, z: Float, a: Float, b: Float, c: Float): Float {
        val l = sqrt(a * a + b * b + c * c)
        return (x * a + y * b + z * c) / l
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
