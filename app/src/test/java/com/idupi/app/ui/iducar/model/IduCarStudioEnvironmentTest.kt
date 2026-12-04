package com.idupi.app.ui.iducar.model

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarStudioEnvironmentTest {

    @Test
    fun `cubemap face centres point along the six axes`() {
        val expected = listOf(
            floatArrayOf(1f, 0f, 0f),
            floatArrayOf(-1f, 0f, 0f),
            floatArrayOf(0f, 1f, 0f),
            floatArrayOf(0f, -1f, 0f),
            floatArrayOf(0f, 0f, 1f),
            floatArrayOf(0f, 0f, -1f),
        )
        expected.forEachIndexed { face, axis ->
            // An odd size has a texel exactly at the face centre.
            assertArrayEquals(axis, IduCarStudioEnvironment.faceDirection(face, 1, 1, 3), 1e-5f)
        }
    }

    @Test
    fun `light comes from above and the sides, not from the floor`() {
        val overhead = IduCarStudioEnvironment.radiance(floatArrayOf(0f, 1f, 0f))[1]
        val side = IduCarStudioEnvironment.radiance(floatArrayOf(0.95f, 0.31f, 0f))[1]
        val wall = IduCarStudioEnvironment.radiance(floatArrayOf(0.5f, 0.31f, 0.81f))[1]
        val floor = IduCarStudioEnvironment.radiance(floatArrayOf(0f, -1f, 0f))[1]
        assertTrue("overhead box brighter than the walls", overhead > wall * 3f)
        assertTrue("side strip brighter than the walls", side > wall * 2f)
        assertTrue("floor is the dimmest", floor < wall)
    }

    @Test
    fun `diffuse light is brighter from above and balanced left to right`() {
        val sh = IduCarStudioEnvironment.irradianceSh()
        assertEquals(12, sh.size)
        for (channel in 0 until 3) {
            assertTrue("ambient is positive", sh[channel] > 0f)
            assertTrue("more light from above", sh[3 + channel] > 0f)
            assertEquals("front/back balanced", 0f, sh[6 + channel], 1e-3f)
            assertEquals("left/right balanced", 0f, sh[9 + channel], 1e-3f)
        }
    }
}
