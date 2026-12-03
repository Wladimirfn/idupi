package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarGaugeTest {

    @Test
    fun `null and NaN values are empty`() {
        assertEquals(0f, gaugeFraction(null, 200f))
        assertEquals(0f, gaugeFraction(Float.NaN, 200f))
    }

    @Test
    fun `the fraction is clamped to zero and one`() {
        assertEquals(0f, gaugeFraction(-5f, 200f))
        assertEquals(1f, gaugeFraction(260f, 200f))
    }

    @Test
    fun `half of the range is half the arc`() {
        assertEquals(0.5f, gaugeFraction(100f, 200f))
        assertEquals(0.75f, gaugeFraction(6000f, 8000f))
    }

    @Test
    fun `an invalid maximum never divides`() {
        assertEquals(0f, gaugeFraction(100f, 0f))
        assertEquals(0f, gaugeFraction(100f, -200f))
    }
}
