package com.idupi.app.ui.iducar.model

import com.idupi.app.ui.iducar.model.IduCarDriveScene.Mode
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarDriveSceneTest {

    private val length = 3.6f
    private val height = 1.5f

    @Test
    fun `parked below the entry threshold and moving above it`() {
        assertEquals(Mode.PARKED, IduCarDriveScene.mode(Mode.PARKED, 0f))
        assertEquals(Mode.PARKED, IduCarDriveScene.mode(Mode.PARKED, 1f))
        assertEquals(Mode.MOVING, IduCarDriveScene.mode(Mode.PARKED, 2f))
        assertEquals(Mode.MOVING, IduCarDriveScene.mode(Mode.MOVING, 60f))
    }

    @Test
    fun `hysteresis keeps the mode between the two thresholds`() {
        // Just above 1 km/h but below the entry threshold: parked stays parked.
        assertEquals(Mode.PARKED, IduCarDriveScene.mode(Mode.PARKED, 1.2f))
        // Once moving, a dip under the entry threshold does not flick back.
        assertEquals(Mode.MOVING, IduCarDriveScene.mode(Mode.MOVING, 1.2f))
        assertEquals(Mode.MOVING, IduCarDriveScene.mode(Mode.MOVING, 0.6f))
        // But a real stop does.
        assertEquals(Mode.PARKED, IduCarDriveScene.mode(Mode.MOVING, 0.4f))
    }

    @Test
    fun `reverse motion looks like forward motion`() {
        assertEquals(Mode.MOVING, IduCarDriveScene.mode(Mode.PARKED, -20f))
    }

    @Test
    fun `invalid speeds count as stopped`() {
        assertEquals(0f, IduCarDriveScene.sanitizeSpeed(Float.NaN), 0f)
        assertEquals(0f, IduCarDriveScene.sanitizeSpeed(Float.POSITIVE_INFINITY), 0f)
        assertEquals(3f, IduCarDriveScene.sanitizeSpeed(-3f), 0f)
        assertEquals(Mode.PARKED, IduCarDriveScene.mode(Mode.MOVING, Float.NaN))
    }

    @Test
    fun `the blend eases to the moving view in about 1 point 2 seconds`() {
        var blend = 0f
        val step = 1f / 60f
        repeat(71) { blend = IduCarDriveScene.advanceBlend(blend, 1f, step) }
        assertTrue("still travelling after 1.18 s", blend < 1f)
        repeat(1) { blend = IduCarDriveScene.advanceBlend(blend, 1f, step) }
        assertEquals(1f, blend, 1e-4f)
    }

    @Test
    fun `the blend never overshoots its target`() {
        assertEquals(1f, IduCarDriveScene.advanceBlend(0.9f, 1f, 10f), 0f)
        assertEquals(0f, IduCarDriveScene.advanceBlend(0.1f, 0f, 10f), 0f)
        assertEquals(0.5f, IduCarDriveScene.advanceBlend(0.5f, 0.5f, 1f), 0f)
        assertEquals(0.5f, IduCarDriveScene.advanceBlend(0.5f, 1f, -1f), 0f)
    }

    @Test
    fun `smoothstep is 0 at the ends and 1 in the middle`() {
        assertEquals(0f, IduCarDriveScene.ease(0f), 0f)
        assertEquals(0.5f, IduCarDriveScene.ease(0.5f), 0f)
        assertEquals(1f, IduCarDriveScene.ease(1f), 0f)
        assertTrue("easing is monotonic", IduCarDriveScene.ease(0.25f) < IduCarDriveScene.ease(0.75f))
    }

    @Test
    fun `the parked framing matches the studio camera`() {
        val framing = IduCarDriveScene.parkedFraming(length, height)
        assertEquals(length * 0.66f, framing.eyeX, 1e-5f)
        assertEquals(height * 0.75f + length * 0.23f, framing.eyeY, 1e-5f)
        assertEquals(length * 1.24f, framing.eyeZ, 1e-5f)
        assertEquals(0f, framing.targetX, 1e-5f)
        assertEquals(-height * 0.12f, framing.targetY, 1e-5f)
    }

    @Test
    fun `the chase camera sits behind and above the car`() {
        val chase = IduCarDriveScene.chaseFraming(length, IduCarDriveScene.chaseAzimuth(1f))
        // Nose at +Z means the camera is at -Z: behind the car.
        assertTrue("camera is behind the nose", chase.eyeZ < 0f)
        assertTrue("camera is above the wheels", chase.eyeY > height * 0.75f)
        assertEquals(0f, chase.eyeX, 1e-4f)
        // It looks forward, past the car, towards its nose.
        assertTrue("aim point is ahead of the car", chase.targetZ > 0f)
    }

    @Test
    fun `the chase azimuth follows the way the nose points`() {
        assertEquals(180f, IduCarDriveScene.chaseAzimuth(1f), 0f)
        assertEquals(0f, IduCarDriveScene.chaseAzimuth(-1f), 0f)
        val reversed = IduCarDriveScene.chaseFraming(length, IduCarDriveScene.chaseAzimuth(-1f))
        assertTrue(reversed.eyeZ > 0f)
        assertTrue(reversed.targetZ < 0f)
    }

    @Test
    fun `the framing starts parked and ends on the chase view`() {
        val parked = IduCarDriveScene.parkedFraming(length, height)
        val chase = IduCarDriveScene.chaseFraming(length, 180f)
        val atZero = IduCarDriveScene.framing(0f, length, height, 180f)
        val atOne = IduCarDriveScene.framing(1f, length, height, 180f)
        assertFramingEquals(parked, atZero)
        assertFramingEquals(chase, atOne)
    }

    @Test
    fun `the camera keeps its height between the two ends`() {
        val low = minOf(
            IduCarDriveScene.parkedFraming(length, height).eyeY,
            IduCarDriveScene.chaseFraming(length, 180f).eyeY,
        )
        val high = maxOf(
            IduCarDriveScene.parkedFraming(length, height).eyeY,
            IduCarDriveScene.chaseFraming(length, 180f).eyeY,
        )
        listOf(0.1f, 0.25f, 0.5f, 0.75f, 0.9f).forEach { blend ->
            val y = IduCarDriveScene.framing(blend, length, height, 180f).eyeY
            assertTrue("height stays inside the two framings at $blend", y in low..high)
        }
    }

    @Test
    fun `the turntable angle converges to zero on the chase view`() {
        assertEquals(0f, IduCarDriveScene.turntableCarAngle(123f, 1f), 1e-4f)
        assertEquals(123f, IduCarDriveScene.turntableCarAngle(123f, 0f), 1e-4f)
        val halfway = IduCarDriveScene.turntableCarAngle(90f, 0.5f)
        assertEquals(45f, halfway, 1e-4f)
    }

    @Test
    fun `the turntable angle folds to the shortest way round`() {
        assertEquals(-30f, IduCarDriveScene.shortestAngle(330f), 1e-4f)
        assertEquals(30f, IduCarDriveScene.shortestAngle(390f), 1e-4f)
    }

    @Test
    fun `the parked angle shows the driver side flank to the camera`() {
        val angle = IduCarDriveScene.parkedCarAngle(1f)
        // Documented R8 side view: about 118 degrees for a +Z nose (298).
        assertEquals(118f, angle, 0.5f)
        val framing = IduCarDriveScene.parkedFraming(length, height)
        val radius = hypot(framing.eyeX, framing.eyeZ)
        val radians = Math.toRadians(angle.toDouble())
        // The car's -X flank (the driver side with the nose at +Z) is square
        // to the camera when its rotated normal matches the camera direction.
        assertEquals(framing.eyeX / radius, -cos(radians).toFloat(), 1e-3f)
        assertEquals(framing.eyeZ / radius, sin(radians).toFloat(), 1e-3f)
    }

    @Test
    fun `a model facing the other way gets the opposite parked angle`() {
        val reversed = IduCarDriveScene.parkedCarAngle(-1f)
        assertEquals(-62f, reversed, 0.5f)
        // Its own driver side is +X, so the angle is half a turn away.
        val radians = Math.toRadians(reversed.toDouble())
        val framing = IduCarDriveScene.parkedFraming(length, height)
        val radius = hypot(framing.eyeX, framing.eyeZ)
        assertEquals(framing.eyeX / radius, cos(radians).toFloat(), 1e-3f)
        assertEquals(framing.eyeZ / radius, -sin(radians).toFloat(), 1e-3f)
    }

    @Test
    fun `the dash offset grows with speed and wraps`() {
        val period = IduCarRoadGeometry.DASH_PERIOD
        // 36 km/h is 10 m/s: one second moves 10 m, wrapped into 0..9.
        assertEquals(1f, IduCarDriveScene.dashOffset(0f, 36f, 1f, period), 1e-4f)
        assertEquals(0f, IduCarDriveScene.dashOffset(0f, 0f, 1f, period), 1e-4f)
        val fast = IduCarDriveScene.dashOffset(0f, 200f, 0.1f, period)
        assertTrue("wrapped into the period", fast >= 0f && fast < period)
    }

    @Test
    fun `a longer frame moves the dashes further`() {
        val short = IduCarDriveScene.dashOffset(0f, 80f, 1f / 60f, 9f)
        val long = IduCarDriveScene.dashOffset(0f, 80f, 1f / 30f, 9f)
        assertTrue(long > short)
    }

    @Test
    fun `the dash offset is stable for a missing period`() {
        assertEquals(0f, IduCarDriveScene.dashOffset(3f, 80f, 0.1f, 0f), 0f)
        assertEquals(0f, IduCarDriveScene.dashOffset(3f, 80f, 0.1f, Float.NaN), 0f)
    }

    @Test
    fun `the nose is found from a front-only feature`() {
        // Head lamps sit at +Z on this model.
        assertEquals(1f, IduCarDriveScene.forwardSign(0f, listOf(1.8f, 1.7f)), 0f)
        assertEquals(-1f, IduCarDriveScene.forwardSign(0f, listOf(-1.8f, -1.7f)), 0f)
        // No feature: keep a defined side.
        assertEquals(1f, IduCarDriveScene.forwardSign(0f, emptyList()), 0f)
    }

    private fun assertFramingEquals(
        expected: IduCarDriveScene.Framing,
        actual: IduCarDriveScene.Framing,
    ) {
        assertEquals(expected.eyeX, actual.eyeX, 1e-4f)
        assertEquals(expected.eyeY, actual.eyeY, 1e-4f)
        assertEquals(expected.eyeZ, actual.eyeZ, 1e-4f)
        assertEquals(expected.targetX, actual.targetX, 1e-4f)
        assertEquals(expected.targetY, actual.targetY, 1e-4f)
        assertEquals(expected.targetZ, actual.targetZ, 1e-4f)
    }
}
