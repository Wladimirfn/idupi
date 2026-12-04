package com.idupi.app.ui.iducar.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarRoadGeometryTest {

    @Test
    fun `the road window is a whole number of dash periods`() {
        val periods = IduCarRoadGeometry.SPAN / IduCarRoadGeometry.DASH_PERIOD
        assertEquals(IduCarRoadGeometry.DASH_COUNT.toFloat(), periods, 1e-4f)
    }

    @Test
    fun `the road runs from behind the camera to ahead of the car`() {
        assertTrue("near end is behind the car", IduCarRoadGeometry.NEAR_Z < 0f)
        assertTrue("far end is ahead of the car", IduCarRoadGeometry.FAR_Z > 0f)
    }

    @Test
    fun `the triangle budget stays under one thousand`() {
        val asphalt = IduCarRoadGeometry.buildMesh(
            IduCarRoadGeometry.asphaltQuads(),
            y = 0f,
            baseColor = floatArrayOf(0.1f, 0.1f, 0.1f, 1f),
            edgeFade = true,
        )
        val dash = IduCarRoadGeometry.buildMesh(
            listOf(IduCarRoadGeometry.dashQuad()),
            y = IduCarRoadGeometry.DASH_LIFT,
            baseColor = floatArrayOf(0.9f, 0.9f, 0.9f, 1f),
            edgeFade = false,
        )
        val dashes = IduCarRoadGeometry.DASH_COUNT * 2
        val total = asphalt.triangleCount + dash.triangleCount * dashes
        assertTrue("road is $total triangles", total < 1000)
    }

    @Test
    fun `there is one dash per lane per slot`() {
        assertEquals(
            IduCarRoadGeometry.DASH_COUNT * 2,
            IduCarRoadGeometry.dashCenters(0f).size,
        )
    }

    @Test
    fun `dashes alternate between the two lane lines`() {
        val centers = IduCarRoadGeometry.dashCenters(0f)
        val left = centers.filter { it.first < 0f }
        val right = centers.filter { it.first > 0f }
        assertEquals(IduCarRoadGeometry.DASH_COUNT, left.size)
        assertEquals(IduCarRoadGeometry.DASH_COUNT, right.size)
        assertEquals(-IduCarRoadGeometry.LANE_OFFSET, left.first().first, 1e-5f)
        assertEquals(IduCarRoadGeometry.LANE_OFFSET, right.first().first, 1e-5f)
    }

    @Test
    fun `the dash slots are evenly spaced`() {
        val centers = IduCarRoadGeometry.dashCenters(0f)
            .filter { it.first < 0f }
            .map { it.second }
            .sorted()
        val spacing = IduCarRoadGeometry.DASH_PERIOD
        centers.zipWithNext().forEach { (a, b) ->
            assertEquals("slot spacing", spacing, b - a, 1e-4f)
        }
    }

    @Test
    fun `crossing the window boundary wraps without a gap`() {
        val before = IduCarRoadGeometry.wrap(IduCarRoadGeometry.NEAR_Z - 0.001f)
        val after = IduCarRoadGeometry.wrap(IduCarRoadGeometry.FAR_Z - 0.001f)
        assertEquals(IduCarRoadGeometry.FAR_Z - 0.001f, before, 1e-3f)
        assertEquals(IduCarRoadGeometry.FAR_Z - 0.001f, after, 1e-3f)
    }

    @Test
    fun `scrolling keeps every dash inside the window`() {
        listOf(0f, 0.5f, 4.5f, 8.9f, 9f, 27f).forEach { scroll ->
            IduCarRoadGeometry.dashCenters(scroll).forEach { (_, z) ->
                assertTrue(
                    "z=$z out of window at scroll=$scroll",
                    z >= IduCarRoadGeometry.NEAR_Z && z < IduCarRoadGeometry.FAR_Z,
                )
            }
        }
    }

    @Test
    fun `scrolling one period looks identical`() {
        val period = IduCarRoadGeometry.DASH_PERIOD
        val before = IduCarRoadGeometry.dashCenters(0.5f).sortedBy { it.second }
        val after = IduCarRoadGeometry.dashCenters(0.5f + period).sortedBy { it.second }
        before.zip(after).forEach { (a, b) ->
            assertEquals("x", a.first, b.first, 1e-4f)
            assertEquals("z", a.second, b.second, 1e-4f)
        }
    }

    @Test
    fun `scrolling towards the camera moves the dashes towards minus Z`() {
        val start = IduCarRoadGeometry.dashCenters(0f).first().second
        val moved = IduCarRoadGeometry.dashCenters(1f).first().second
        // The first dash has not wrapped yet, so it moved exactly one metre back.
        assertEquals(start - 1f, moved, 1e-4f)
    }

    @Test
    fun `the dash mesh is a quad of two triangles`() {
        val mesh = IduCarRoadGeometry.buildMesh(
            listOf(IduCarRoadGeometry.dashQuad()),
            y = IduCarRoadGeometry.DASH_LIFT,
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            edgeFade = false,
        )
        assertEquals(4, mesh.vertexCount)
        assertEquals(2, mesh.triangleCount)
        assertEquals(4 * 3, mesh.positions.size)
        assertEquals(6, mesh.indices.size)
        assertEquals(IduCarRoadGeometry.DASH_HALF_WIDTH * 2f, mesh.positions[3] - mesh.positions[0], 1e-5f)
    }

    @Test
    fun `the quad winding faces up`() {
        val mesh = IduCarRoadGeometry.buildMesh(
            listOf(IduCarRoadGeometry.dashQuad()),
            y = 0f,
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            edgeFade = false,
        )
        fun p(i: Int) = floatArrayOf(
            mesh.positions[i * 3],
            mesh.positions[i * 3 + 1],
            mesh.positions[i * 3 + 2],
        )
        val a = p(mesh.indices[0].toInt())
        val b = p(mesh.indices[1].toInt())
        val c = p(mesh.indices[2].toInt())
        val e1 = floatArrayOf(b[0] - a[0], b[1] - a[1], b[2] - a[2])
        val e2 = floatArrayOf(c[0] - a[0], c[1] - a[1], c[2] - a[2])
        val normalY = e1[2] * e2[0] - e1[0] * e2[2]
        assertTrue("normal points up, got $normalY", normalY > 0f)
    }

    @Test
    fun `the asphalt is opaque over the lane and fades on the shoulder`() {
        assertEquals(1f, IduCarRoadGeometry.edgeAlpha(0f), 0f)
        assertEquals(1f, IduCarRoadGeometry.edgeAlpha(IduCarRoadGeometry.HALF_WIDTH), 1e-5f)
        assertEquals(0f, IduCarRoadGeometry.edgeAlpha(IduCarRoadGeometry.HALF_WIDTH + IduCarRoadGeometry.SHOULDER_WIDTH), 1e-5f)
        val mid = IduCarRoadGeometry.edgeAlpha(IduCarRoadGeometry.HALF_WIDTH + IduCarRoadGeometry.SHOULDER_WIDTH / 2f)
        assertTrue("shoulder falls off smoothly", mid > 0f && mid < 1f)
    }

    @Test
    fun `the road dissolves into the background ahead`() {
        assertEquals(1f, IduCarRoadGeometry.fadeAlpha(IduCarRoadGeometry.NEAR_Z), 1e-5f)
        assertEquals(0f, IduCarRoadGeometry.fadeAlpha(IduCarRoadGeometry.FAR_Z), 1e-5f)
        val mid = IduCarRoadGeometry.fadeAlpha((IduCarRoadGeometry.NEAR_Z + IduCarRoadGeometry.FAR_Z) / 2f)
        assertEquals("still solid under the car", 1f, mid, 1e-5f)
    }

    @Test
    fun `the near shoulder mesh carries the fade in its vertex alpha`() {
        val quads = IduCarRoadGeometry.asphaltQuads()
        val shoulder = IduCarRoadGeometry.buildMesh(
            listOf(quads[1]),
            y = 0f,
            baseColor = floatArrayOf(0.05f, 0.05f, 0.05f, 1f),
            edgeFade = true,
        )
        val alphas = (0 until shoulder.vertexCount).map { shoulder.colors[it * 4 + 3] }
        assertTrue("inner edge opaque", alphas.max() > 0.9f)
        assertTrue("outer edge transparent", alphas.min() < 0.1f)
    }

    @Test
    fun `the asphalt mesh keeps its triangles two per quad`() {
        val mesh = IduCarRoadGeometry.buildMesh(
            IduCarRoadGeometry.asphaltQuads(),
            y = 0f,
            baseColor = floatArrayOf(0.1f, 0.1f, 0.1f, 1f),
            edgeFade = false,
        )
        assertEquals(IduCarRoadGeometry.asphaltQuads().size * 2, mesh.triangleCount)
        assertEquals(IduCarRoadGeometry.asphaltQuads().size * 4, mesh.vertexCount)
    }
}
