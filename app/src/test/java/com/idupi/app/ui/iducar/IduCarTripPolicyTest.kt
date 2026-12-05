package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarTripPolicyTest {

    private val origin = IduCarMiniMapPoint(-33.4489, -70.6693)

    @Test
    fun `the cockpit start is remembered and the first fix adds no distance`() {
        val started = IduCarTripPolicy.start(nowElapsedMs = 1_000L)
        val afterFix = IduCarTripPolicy.onFix(
            state = started,
            point = origin,
            nowElapsedMs = 2_000L,
        )
        assertEquals(1_000L, afterFix.startElapsedMs)
        assertEquals(0.0, afterFix.distanceMeters, 0.001)
        assertEquals(origin, afterFix.lastPoint)
    }

    @Test
    fun `a real move between fixes is added to the trip`() {
        val first = IduCarTripPolicy.onFix(
            state = IduCarTripPolicy.start(0L),
            point = IduCarMiniMapPoint(0.0, 0.0),
            nowElapsedMs = 1_000L,
        )
        val second = IduCarTripPolicy.onFix(
            state = first,
            point = IduCarMiniMapPoint(0.0, 0.001),
            nowElapsedMs = 2_000L,
        )
        // 0.001 degrees of longitude at the equator is about 111 m.
        assertTrue(second.distanceMeters in 100.0..120.0)
    }

    @Test
    fun `gps drift below three metres is ignored`() {
        val first = IduCarTripPolicy.onFix(
            state = IduCarTripPolicy.start(0L),
            point = IduCarMiniMapPoint(0.0, 0.0),
            nowElapsedMs = 1_000L,
        )
        val second = IduCarTripPolicy.onFix(
            state = first,
            point = IduCarMiniMapPoint(0.0, 0.00001),
            nowElapsedMs = 2_000L,
        )
        assertEquals(0.0, second.distanceMeters, 0.001)
    }

    @Test
    fun `a long gap is not counted as a continuous segment`() {
        val first = IduCarTripPolicy.onFix(
            state = IduCarTripPolicy.start(0L),
            point = IduCarMiniMapPoint(0.0, 0.0),
            nowElapsedMs = 1_000L,
        )
        val second = IduCarTripPolicy.onFix(
            state = first,
            point = IduCarMiniMapPoint(0.0, 0.001),
            nowElapsedMs = 1_000L + IduCarTripPolicy.MAX_FIX_GAP_MS + 1L,
        )
        assertEquals(0.0, second.distanceMeters, 0.001)
    }

    @Test
    fun `an impossible jump between fixes is ignored`() {
        val first = IduCarTripPolicy.onFix(
            state = IduCarTripPolicy.start(0L),
            point = IduCarMiniMapPoint(0.0, 0.0),
            nowElapsedMs = 1_000L,
        )
        val second = IduCarTripPolicy.onFix(
            state = first,
            point = IduCarMiniMapPoint(1.0, 1.0),
            nowElapsedMs = 2_000L,
        )
        assertEquals(0.0, second.distanceMeters, 0.001)
    }

    @Test
    fun `an invalid fix changes no distance and keeps the start`() {
        val started = IduCarTripPolicy.start(1_500L)
        val afterFix = IduCarTripPolicy.onFix(
            state = started,
            point = IduCarMiniMapPoint(Double.NaN, 0.0),
            nowElapsedMs = 2_000L,
        )
        assertEquals(1_500L, afterFix.startElapsedMs)
        assertEquals(0.0, afterFix.distanceMeters, 0.001)
        assertNull(afterFix.lastPoint)
    }

    @Test
    fun `the duration runs from the cockpit start`() {
        val state = IduCarTripPolicy.start(nowElapsedMs = 10_000L)
        assertEquals(60_000L, IduCarTripPolicy.durationMillis(state, 70_000L))
        assertEquals(0L, IduCarTripPolicy.durationMillis(state, 5_000L))
        assertNull(IduCarTripPolicy.durationMillis(IduCarTripState(), 70_000L))
    }
}
