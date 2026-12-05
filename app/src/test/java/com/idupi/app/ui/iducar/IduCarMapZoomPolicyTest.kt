package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMapZoomPolicyTest {

    private fun step(
        state: IduCarMapZoomState,
        nowMs: Long,
        speedKmh: Float?,
        routeActive: Boolean = false,
    ) = IduCarMapZoomPolicy.step(state, nowMs, speedKmh, routeActive)

    @Test
    fun `the resting map uses the overview zoom and streets are closer`() {
        assertEquals(IduCarMiniMapPolicy.DEFAULT_ZOOM, IduCarMapZoomPolicy.NORMAL_ZOOM)
        assertTrue(IduCarMapZoomPolicy.NORMAL_ZOOM < IduCarMapZoomPolicy.STREETS_ZOOM)
        assertEquals(
            IduCarMapZoomPolicy.STREETS_ZOOM,
            IduCarMapZoomPolicy.zoomFor(IduCarMapZoomState(streetsZoomed = true)),
        )
        assertEquals(
            IduCarMapZoomPolicy.NORMAL_ZOOM,
            IduCarMapZoomPolicy.zoomFor(IduCarMapZoomState(streetsZoomed = false)),
        )
    }

    @Test
    fun `moving above eight for two seconds zooms in`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 9f)
        state = step(state, nowMs = 1_999L, speedKmh = 9f)
        assertFalse(state.streetsZoomed)
        state = step(state, nowMs = 2_000L, speedKmh = 9f)
        assertTrue(state.streetsZoomed)
        assertEquals(IduCarMapZoomPolicy.STREETS_ZOOM, IduCarMapZoomPolicy.zoomFor(state))
    }

    @Test
    fun `exactly eight does not start the drive timer`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 8f)
        state = step(state, nowMs = 5_000L, speedKmh = 8f)
        assertFalse(state.streetsZoomed)
    }

    @Test
    fun `a speed dip before the hold restarts the timer`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f)
        state = step(state, nowMs = 1_000L, speedKmh = 5f)
        state = step(state, nowMs = 1_500L, speedKmh = 50f)
        state = step(state, nowMs = 3_000L, speedKmh = 50f)
        assertFalse(state.streetsZoomed)
        state = step(state, nowMs = 3_500L, speedKmh = 50f)
        assertTrue(state.streetsZoomed)
    }

    @Test
    fun `hysteresis keeps the zoom between parked and drive speeds`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f)
        state = step(state, nowMs = 2_000L, speedKmh = 50f)
        assertTrue(state.streetsZoomed)

        state = step(state, nowMs = 5_000L, speedKmh = 5f)
        state = step(state, nowMs = 20_000L, speedKmh = 5f)
        assertTrue(state.streetsZoomed)
    }

    @Test
    fun `parked for eight seconds returns to the normal zoom`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f)
        state = step(state, nowMs = 2_000L, speedKmh = 50f)
        state = step(state, nowMs = 3_000L, speedKmh = 0f)
        state = step(state, nowMs = 10_999L, speedKmh = 0f)
        assertTrue(state.streetsZoomed)
        state = step(state, nowMs = 11_000L, speedKmh = 0f)
        assertFalse(state.streetsZoomed)
        assertEquals(IduCarMapZoomPolicy.NORMAL_ZOOM, IduCarMapZoomPolicy.zoomFor(state))
    }

    @Test
    fun `a short stop keeps the zoom`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f)
        state = step(state, nowMs = 2_000L, speedKmh = 50f)
        state = step(state, nowMs = 3_000L, speedKmh = 0f)
        state = step(state, nowMs = 8_000L, speedKmh = 50f)
        assertTrue(state.streetsZoomed)
        assertEquals(null, state.slowSinceElapsedMs)
    }

    @Test
    fun `the end of the own route returns to the normal zoom immediately`() {
        var state = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f, routeActive = true)
        state = step(state, nowMs = 2_000L, speedKmh = 50f, routeActive = true)
        assertTrue(state.streetsZoomed)

        state = step(state, nowMs = 2_500L, speedKmh = 50f, routeActive = false)
        assertFalse(state.streetsZoomed)
        assertFalse(state.routeActive)
    }

    @Test
    fun `an unknown speed freezes the decision`() {
        var zoomed = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = 50f)
        zoomed = step(zoomed, nowMs = 2_000L, speedKmh = 50f)
        zoomed = step(zoomed, nowMs = 30_000L, speedKmh = null)
        assertTrue(zoomed.streetsZoomed)

        var parked = step(IduCarMapZoomState(), nowMs = 0L, speedKmh = null)
        parked = step(parked, nowMs = 30_000L, speedKmh = null)
        assertFalse(parked.streetsZoomed)
    }

    @Test
    fun `a backwards clock restarts the hold instead of locking it`() {
        var state = step(IduCarMapZoomState(), nowMs = 5_000L, speedKmh = 50f)
        state = step(state, nowMs = 1_000L, speedKmh = 50f)
        state = step(state, nowMs = 3_000L, speedKmh = 50f)
        assertTrue(state.streetsZoomed)
    }
}
