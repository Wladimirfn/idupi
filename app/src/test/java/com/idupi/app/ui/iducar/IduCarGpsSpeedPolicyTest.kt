package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarGpsSpeedPolicyTest {

    private fun fix(latitude: Double, seconds: Double, accuracy: Float = 4f) =
        IduCarGpsFix(latitude, -72.97, (seconds * 1000).toLong(), accuracy)

    @Test
    fun `the chip's reported speed wins`() {
        assertEquals(50.4f, IduCarGpsSpeedPolicy.speedKmh(14f, null, fix(-41.48, 0.0))!!, 0.01f)
    }

    @Test
    fun `speed between fixes when the chip reports none`() {
        // 0.000126 degrees of latitude is about 14 m: 14 m/s is 50 km/h.
        val speed = IduCarGpsSpeedPolicy.speedKmh(null, fix(-41.48, 0.0), fix(-41.480126, 1.0))!!
        assertEquals(50.4f, speed, 1.5f)
    }

    @Test
    fun `jitter inside the accuracy is standing still`() {
        // About 5 m apart with 4 m accuracy each: a parked car.
        assertEquals(0f, IduCarGpsSpeedPolicy.speedKmh(null, fix(-41.48, 0.0), fix(-41.480045, 1.0))!!, 0f)
    }

    @Test
    fun `no estimate without a usable previous fix`() {
        assertNull(IduCarGpsSpeedPolicy.speedKmh(null, null, fix(-41.48, 0.0)))
        assertNull(IduCarGpsSpeedPolicy.speedKmh(null, fix(-41.48, 0.0), fix(-41.49, 30.0)))
        assertNull(IduCarGpsSpeedPolicy.speedKmh(Float.NaN, null, fix(-41.48, 0.0)))
    }

    @Test
    fun `speed goes stale without fixes`() {
        assertTrue(IduCarGpsSpeedPolicy.isStale(null, 10_000L))
        assertFalse(IduCarGpsSpeedPolicy.isStale(8_000L, 10_000L))
        assertTrue(IduCarGpsSpeedPolicy.isStale(1_000L, 10_000L))
    }
}
