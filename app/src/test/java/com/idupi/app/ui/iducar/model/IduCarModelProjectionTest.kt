package com.idupi.app.ui.iducar.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarModelProjectionTest {

    private val identity = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    @Test
    fun `the origin maps to the screen centre`() {
        val point = IduCarModelProjection.project(identity, 0f, 0f, 0f, 800, 400)!!
        assertEquals(400f, point.x, 0.001f)
        assertEquals(200f, point.y, 0.001f)
    }

    @Test
    fun `a translation matrix shifts the point`() {
        val translated = identity.copyOf().also {
            it[12] = 0.5f
            it[13] = 0.5f
        }
        val point = IduCarModelProjection.project(translated, 0f, 0f, 0f, 800, 400)!!
        assertEquals(600f, point.x, 0.001f)
        assertEquals(100f, point.y, 0.001f)
    }

    @Test
    fun `a point behind the camera is rejected`() {
        val behind = identity.copyOf().also { it[11] = -1f } // clipW = -z
        assertNull(IduCarModelProjection.project(behind, 0f, 0f, 1f, 800, 400))
    }

    @Test
    fun `a point outside the depth range is rejected`() {
        val far = identity.copyOf().also { it[10] = 2f }
        assertNull(IduCarModelProjection.project(far, 0f, 0f, 2f, 800, 400))
    }

    @Test
    fun `matrix multiplication follows column major order`() {
        val translation = identity.copyOf().also {
            it[12] = 3f
            it[13] = 4f
        }
        val product = IduCarModelProjection.multiply(identity, translation)
        assertEquals(3f, product[12], 0.001f)
        assertEquals(4f, product[13], 0.001f)
    }

    @Test
    fun `an empty size never projects`() {
        assertNull(IduCarModelProjection.project(identity, 0f, 0f, 0f, 0, 400))
    }
}
