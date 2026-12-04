package com.idupi.app.ui.iducar.model

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarParkedPoseTest {

    @Test
    fun `a horizontal drag turns the car 0 point 4 degrees per pixel`() {
        assertEquals(40f, IduCarParkedPose.drag(0f, 100f), 1e-4f)
        assertEquals(-40f, IduCarParkedPose.drag(0f, -100f), 1e-4f)
        assertEquals(10f, IduCarParkedPose.drag(-30f, 100f), 1e-4f)
    }

    @Test
    fun `the drag angle folds to the shortest way round`() {
        assertEquals(20f, IduCarParkedPose.drag(350f, 75f), 1e-4f)
        assertEquals(-20f, IduCarParkedPose.drag(-350f, -75f), 1e-4f)
    }

    @Test
    fun `a non-finite drag keeps the current angle`() {
        assertEquals(12f, IduCarParkedPose.drag(12f, Float.NaN), 1e-4f)
        assertEquals(12f, IduCarParkedPose.drag(12f, Float.POSITIVE_INFINITY), 1e-4f)
    }

    @Test
    fun `release inertia stops in under 600 milliseconds`() {
        var spin = IduCarParkedPose.Spin(
            angleDegrees = 0f,
            velocityDps = IduCarParkedPose.MAX_INERTIA_DPS,
        )
        var elapsed = 0f
        val dt = 1f / 60f
        while (elapsed < 0.6f && spin.velocityDps != 0f) {
            spin = IduCarParkedPose.advance(spin.angleDegrees, spin.velocityDps, dt)
            elapsed += dt
        }
        assertEquals(0f, spin.velocityDps, 0f)
        assertTrue("inertia still alive after ${elapsed}s", elapsed < 0.6f)
        assertTrue("the car should have turned", abs(spin.angleDegrees) > 1f)
    }

    @Test
    fun `a slow release also stops`() {
        var spin = IduCarParkedPose.Spin(angleDegrees = 0f, velocityDps = 40f)
        repeat(10) {
            spin = IduCarParkedPose.advance(spin.angleDegrees, spin.velocityDps, 1f / 30f)
        }
        assertEquals(0f, spin.velocityDps, 0f)
    }

    @Test
    fun `a frame at rest does not move the angle`() {
        val spin = IduCarParkedPose.advance(42f, 0f, 1f / 30f)
        assertEquals(42f, spin.angleDegrees, 1e-4f)
        assertEquals(0f, spin.velocityDps, 0f)
    }

    @Test
    fun `the angle wraps while spinning`() {
        val spin = IduCarParkedPose.advance(179f, 700f, 0.1f)
        assertTrue(spin.angleDegrees >= -180f && spin.angleDegrees < 180f)
    }

    @Test
    fun `a release velocity is clamped`() {
        assertEquals(IduCarParkedPose.MAX_INERTIA_DPS, IduCarParkedPose.inertia(9_000f), 0f)
        assertEquals(-IduCarParkedPose.MAX_INERTIA_DPS, IduCarParkedPose.inertia(-9_000f), 0f)
        assertEquals(0f, IduCarParkedPose.inertia(Float.NaN), 0f)
    }
}
