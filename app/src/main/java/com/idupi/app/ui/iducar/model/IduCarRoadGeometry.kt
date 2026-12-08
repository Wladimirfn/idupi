package com.idupi.app.ui.iducar.model

import kotlin.math.abs

/**
 * Procedural road for the R5 driving scene, built as plain numbers so the
 * triangle budget and the dash layout are testable on the JVM.
 *
 * Everything is expressed in chase space: the car sits at the origin, the
 * camera behind it at negative Z looking towards +Z, and the road runs from
 * [NEAR_Z] (under the camera) to [FAR_Z] (ahead, where it dissolves into the
 * background). A model whose nose points the other way is handled by the
 * renderer, which turns the whole road 180° about Y.
 *
 * The static part is the asphalt plus two soft shoulders, split along Z so the
 * far end can fade out; the animated part is [DASH_COUNT] dashes per lane line,
 * each with its own transform so the renderer only moves them. Total: well
 * under one thousand triangles.
 */
internal object IduCarRoadGeometry {

    /** Half width of the drivable asphalt, metres. */
    const val HALF_WIDTH = 3.4f

    /** Width of each soft shoulder outside the asphalt, metres. */
    const val SHOULDER_WIDTH = 6f

    /** Where the road starts, under the chase camera, metres along Z. */
    const val NEAR_Z = -12f

    /** Metres between the start of one dash and the next. */
    const val DASH_PERIOD = 9f

    /** Length of a dash, metres. */
    const val DASH_LENGTH = 4.2f

    /** Half width of each lane line, metres. */
    const val DASH_HALF_WIDTH = 0.09f

    /** Distance from the centre line to each lane line, metres. */
    const val LANE_OFFSET = 1.55f

    /** Number of dashes per lane line. */
    const val DASH_COUNT = 5

    /** Far end of the road, a whole number of dash periods past [NEAR_Z]. */
    const val FAR_Z = NEAR_Z + DASH_COUNT * DASH_PERIOD

    /** Length of the road along Z, an exact multiple of [DASH_PERIOD]. */
    const val SPAN = FAR_Z - NEAR_Z

    /** Segments the static asphalt is split into along Z, for a smooth fade. */
    const val ASPHALT_SEGMENTS = 8

    /** Height above the asphalt, to beat z-fighting with the body decals. */
    const val DASH_LIFT = 0.012f

    /** A horizontal quad centred at (centerX, centerZ). */
    data class Quad(
        val centerX: Float,
        val centerZ: Float,
        val halfWidth: Float,
        val halfLength: Float,
    )

    /**
     * Flat vertex data for a set of quads, laid out for Filament's
     * VertexBuffer: position, colour (which carries the soft edge falloff) and
     * a UV pair. The normal is constant +Y and is supplied by the caller.
     */
    data class Mesh(
        val positions: FloatArray,
        val colors: FloatArray,
        val uvs: FloatArray,
        val indices: ShortArray,
        val vertexCount: Int,
        val triangleCount: Int,
    )

    /**
     * The static asphalt and its two shoulders, split into
     * [ASPHALT_SEGMENTS] bands so the far end fades smoothly instead of
     * ending on a hard line.
     */
    fun asphaltQuads(): List<Quad> {
        val quads = ArrayList<Quad>(ASPHALT_SEGMENTS * 3)
        val bandLength = SPAN / ASPHALT_SEGMENTS
        val shoulderHalfWidth = SHOULDER_WIDTH / 2f
        for (i in 0 until ASPHALT_SEGMENTS) {
            val centerZ = NEAR_Z + bandLength * (i + 0.5f)
            quads += Quad(0f, centerZ, HALF_WIDTH, bandLength / 2f)
            quads += Quad(-(HALF_WIDTH + shoulderHalfWidth), centerZ, shoulderHalfWidth, bandLength / 2f)
            quads += Quad(HALF_WIDTH + shoulderHalfWidth, centerZ, shoulderHalfWidth, bandLength / 2f)
        }
        return quads
    }

    /**
     * A single dash: the geometry of every dash entity, centred on the origin
     * so a transform can place it directly at [dashCenters]' coordinates.
     */
    fun dashQuad(): Quad = Quad(0f, 0f, DASH_HALF_WIDTH, DASH_LENGTH / 2f)

    /**
     * Centre Z of dash slot [index] before scrolling. Slots sit in the middle
     * of their period, so none of them lands exactly on the window boundary
     * where the wrap would be ambiguous.
     */
    fun dashSlotZ(index: Int): Float = NEAR_Z + DASH_PERIOD * (index + 0.5f)

    /** Smooth 1 → 0 falloff across a shoulder, so its outer edge vanishes. */
    fun edgeAlpha(x: Float): Float {
        val distance = abs(x)
        val inner = HALF_WIDTH
        val outer = HALF_WIDTH + SHOULDER_WIDTH
        if (distance <= inner) return 1f
        if (distance >= outer) return 0f
        val t = (distance - inner) / (outer - inner)
        val smooth = t * t * (3f - 2f * t)
        return 1f - smooth
    }

    /**
     * Opacity along Z: solid near the car and dissolving into the background
     * over the last quarter of the road, so it has no hard far edge.
     */
    fun fadeAlpha(z: Float): Float {
        val start = NEAR_Z + SPAN * 0.55f
        if (z <= start) return 1f
        if (z >= FAR_Z) return 0f
        val t = (z - start) / (FAR_Z - start)
        val smooth = t * t * (3f - 2f * t)
        return 1f - smooth
    }

    /**
     * Centre (x, z) of every dash for a road scrolled [scroll] metres. Each
     * dash keeps a fixed slot spaced one [DASH_PERIOD] apart and wraps around
     * the window, so a dash leaving the near end reappears at the far end
     * without a gap. Increasing [scroll] moves the dashes towards the camera,
     * i.e. towards -Z.
     */
    fun dashCenters(scroll: Float): List<Pair<Float, Float>> {
        val offset = if (scroll.isFinite()) scroll else 0f
        val out = ArrayList<Pair<Float, Float>>(DASH_COUNT * 2)
        for (lane in 0..1) {
            val laneX = if (lane == 0) -LANE_OFFSET else LANE_OFFSET
            for (i in 0 until DASH_COUNT) {
                out += laneX to wrap(dashSlotZ(i) - offset)
            }
        }
        return out
    }

    /** Folds a dash z back into [NEAR_Z, FAR_Z), keeping the spacing exact. */
    fun wrap(z: Float): Float {
        if (!z.isFinite()) return NEAR_Z
        var value = z
        while (value < NEAR_Z) value += SPAN
        while (value >= FAR_Z) value -= SPAN
        return value
    }

    /**
     * Builds one mesh for [quads]. [baseColor] is linear RGB plus an alpha that
     * multiplies the vertex colour; when [edgeFade] is set the alpha follows
     * [edgeAlpha] across X and [fadeAlpha] along Z, so the strip dissolves into
     * the background on all open sides.
     */
    fun buildMesh(
        quads: List<Quad>,
        y: Float,
        baseColor: FloatArray,
        edgeFade: Boolean,
    ): Mesh {
        val vertexCount = quads.size * 4
        val positions = FloatArray(vertexCount * 3)
        val colors = FloatArray(vertexCount * 4)
        val uvs = FloatArray(vertexCount * 2)
        val indices = ShortArray(quads.size * 6)
        var vertex = 0
        var index = 0
        quads.forEach { quad ->
            val minX = quad.centerX - quad.halfWidth
            val maxX = quad.centerX + quad.halfWidth
            val minZ = quad.centerZ - quad.halfLength
            val maxZ = quad.centerZ + quad.halfLength
            val corners = arrayOf(
                floatArrayOf(minX, minZ),
                floatArrayOf(maxX, minZ),
                floatArrayOf(maxX, maxZ),
                floatArrayOf(minX, maxZ),
            )
            corners.forEach { corner ->
                val x = corner[0]
                val z = corner[1]
                positions[vertex * 3] = x
                positions[vertex * 3 + 1] = y
                positions[vertex * 3 + 2] = z
                uvs[vertex * 2] = (x - minX) / (maxX - minX)
                uvs[vertex * 2 + 1] = (z - minZ) / (maxZ - minZ)
                val fade = if (edgeFade) edgeAlpha(x) * fadeAlpha(z) else 1f
                colors[vertex * 4] = baseColor[0]
                colors[vertex * 4 + 1] = baseColor[1]
                colors[vertex * 4 + 2] = baseColor[2]
                colors[vertex * 4 + 3] = baseColor[3] * fade
                vertex++
            }
            // Clockwise from above so the normal is +Y under Filament's
            // counter-clockwise front face rule.
            indices[index++] = (vertex - 4).toShort()
            indices[index++] = (vertex - 2).toShort()
            indices[index++] = (vertex - 3).toShort()
            indices[index++] = (vertex - 4).toShort()
            indices[index++] = (vertex - 1).toShort()
            indices[index++] = (vertex - 2).toShort()
        }
        return Mesh(
            positions = positions,
            colors = colors,
            uvs = uvs,
            indices = indices,
            vertexCount = vertexCount,
            triangleCount = quads.size * 2,
        )
    }
}
