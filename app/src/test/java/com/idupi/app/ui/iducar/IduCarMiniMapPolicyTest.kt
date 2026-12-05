package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMiniMapPolicyTest {

    @Test
    fun `fine grant is precise`() {
        assertEquals(
            IduCarMiniMapAccess.PRECISE,
            IduCarMiniMapPolicy.access(fineGranted = true, coarseGranted = true),
        )
        assertEquals(
            IduCarMiniMapAccess.PRECISE,
            IduCarMiniMapPolicy.access(fineGranted = true, coarseGranted = false),
        )
    }

    @Test
    fun `coarse only is its own state`() {
        assertEquals(
            IduCarMiniMapAccess.COARSE_ONLY,
            IduCarMiniMapPolicy.access(fineGranted = false, coarseGranted = true),
        )
    }

    @Test
    fun `no grant needs permission`() {
        assertEquals(
            IduCarMiniMapAccess.MISSING,
            IduCarMiniMapPolicy.access(fineGranted = false, coarseGranted = false),
        )
    }

    @Test
    fun `only the missing state asks on first show`() {
        assertTrue(IduCarMiniMapPolicy.shouldRequestOnFirstShow(IduCarMiniMapAccess.MISSING))
        assertFalse(IduCarMiniMapPolicy.shouldRequestOnFirstShow(IduCarMiniMapAccess.COARSE_ONLY))
        assertFalse(IduCarMiniMapPolicy.shouldRequestOnFirstShow(IduCarMiniMapAccess.PRECISE))
    }

    @Test
    fun `speed above five means moving`() {
        assertTrue(IduCarMiniMapPolicy.isMoving(5.1f, null))
        assertTrue(IduCarMiniMapPolicy.isMoving(50f, null))
    }

    @Test
    fun `exactly five is not moving`() {
        assertFalse(IduCarMiniMapPolicy.isMoving(5f, null))
        assertFalse(IduCarMiniMapPolicy.isMoving(0f, IduCarDrivingState.Parked))
    }

    @Test
    fun `a car that reports moving is moving even without speed`() {
        assertTrue(IduCarMiniMapPolicy.isMoving(null, IduCarDrivingState.Moving(null)))
        assertTrue(IduCarMiniMapPolicy.isMoving(0f, IduCarDrivingState.Moving(40)))
    }

    @Test
    fun `unknown or parked without speed keeps gestures`() {
        assertFalse(IduCarMiniMapPolicy.isMoving(null, IduCarDrivingState.Unknown))
        assertFalse(IduCarMiniMapPolicy.isMoving(null, IduCarDrivingState.Parked))
        assertFalse(IduCarMiniMapPolicy.isMoving(null, null))
    }

    @Test
    fun `invalid speeds are ignored`() {
        assertFalse(IduCarMiniMapPolicy.isMoving(Float.NaN, null))
        assertFalse(IduCarMiniMapPolicy.isMoving(Float.POSITIVE_INFINITY, null))
        assertFalse(IduCarMiniMapPolicy.isMoving(-10f, null))
    }

    @Test
    fun `interactive is the inverse of moving`() {
        assertFalse(IduCarMiniMapPolicy.isInteractive(60f, IduCarDrivingState.Moving(60)))
        assertTrue(IduCarMiniMapPolicy.isInteractive(0f, IduCarDrivingState.Parked))
    }

    @Test
    fun `bearing points north east south and west`() {
        assertEquals(0f, IduCarMiniMapPolicy.bearingBetween(0.0, 0.0, 1.0, 0.0), 0.01f)
        assertEquals(90f, IduCarMiniMapPolicy.bearingBetween(0.0, 0.0, 0.0, 1.0), 0.01f)
        assertEquals(180f, IduCarMiniMapPolicy.bearingBetween(1.0, 0.0, 0.0, 0.0), 0.01f)
        assertEquals(270f, IduCarMiniMapPolicy.bearingBetween(0.0, 1.0, 0.0, 0.0), 0.01f)
    }

    @Test
    fun `normalize wraps negative and overflow values`() {
        assertEquals(350f, IduCarMiniMapPolicy.normalizeDegrees(-10f), 0.001f)
        assertEquals(10f, IduCarMiniMapPolicy.normalizeDegrees(370f), 0.001f)
        assertEquals(0f, IduCarMiniMapPolicy.normalizeDegrees(360f), 0.001f)
    }

    @Test
    fun `reported bearing wins only while actually moving`() {
        assertEquals(
            87.5f,
            IduCarMiniMapPolicy.resolveHeading(87.5f, 10f, 40f)!!,
            0.01f,
        )
        assertEquals(
            10f,
            IduCarMiniMapPolicy.resolveHeading(87.5f, 10f, 1f)!!,
            0.01f,
        )
        assertEquals(
            10f,
            IduCarMiniMapPolicy.resolveHeading(null, 10f, 40f)!!,
            0.01f,
        )
        assertEquals(null, IduCarMiniMapPolicy.resolveHeading(null, null, 40f))
        assertEquals(
            350f,
            IduCarMiniMapPolicy.resolveHeading(-10f, null, 40f)!!,
            0.01f,
        )
    }

    @Test
    fun `distance between one degree of latitude is about 111 km`() {
        val meters = IduCarMiniMapPolicy.distanceMeters(0.0, 0.0, 1.0, 0.0)
        assertTrue(meters in 110_000.0..112_000.0)
        assertEquals(0.0, IduCarMiniMapPolicy.distanceMeters(5.0, 5.0, 5.0, 5.0), 0.001)
    }

    @Test
    fun `a fix is valid only inside the globe`() {
        assertTrue(IduCarMiniMapPolicy.isValidFix(-33.4489, -70.6693))
        assertFalse(IduCarMiniMapPolicy.isValidFix(null, -70.6693))
        assertFalse(IduCarMiniMapPolicy.isValidFix(-33.4489, null))
        assertFalse(IduCarMiniMapPolicy.isValidFix(91.0, 0.0))
        assertFalse(IduCarMiniMapPolicy.isValidFix(0.0, 181.0))
        assertFalse(IduCarMiniMapPolicy.isValidFix(Double.NaN, 0.0))
    }

    @Test
    fun `the first map position always pushes`() {
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(null, 10_000L, 0.0, moving = false))
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(null, 10_000L, Double.NaN, moving = false))
    }

    @Test
    fun `the map never pushes more than once per second`() {
        assertFalse(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 1_500L, 60.0, moving = true))
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 2_000L, 1.0, moving = true))
    }

    @Test
    fun `a parked map only pushes after a five metre move`() {
        assertFalse(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 5_000L, 2.0, moving = false))
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 5_000L, 5.0, moving = false))
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 5_000L, 8.0, moving = false))
    }

    @Test
    fun `an unknown distance does not move a parked map`() {
        assertFalse(IduCarMiniMapPolicy.shouldPushPosition(1_000L, 5_000L, Double.NaN, moving = false))
    }

    @Test
    fun `a backwards clock does not block the map`() {
        assertTrue(IduCarMiniMapPolicy.shouldPushPosition(5_000L, 1_000L, 0.0, moving = false))
    }

    @Test
    fun `the focus resize waits for the map animation to settle`() {
        assertTrue(
            IduCarMiniMapPolicy.RESIZE_SETTLE_MS > IduCarMapFocusPolicy.ANIMATION_MS,
        )
    }
}
