package com.idupi.app.data.phone.bubble

import kotlin.math.PI
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleLiquidPhysicsTest {

    private val cornerRadius = 66f

    @Test
    fun `wave phases advance continuously without reversing and stay wrapped`() {
        val physics = BubbleLiquidPhysics()
        val startSecondary = physics.secondaryPhase
        var previousPrimary = physics.primaryPhase
        var wraps = 0
        repeat(400) {
            val snap = physics.step(0.025f)
            assertTrue(snap.primaryPhase >= 0f && snap.primaryPhase < (2.0 * PI).toFloat())
            assertTrue(snap.secondaryPhase >= 0f && snap.secondaryPhase < (2.0 * PI).toFloat())
            if (snap.primaryPhase < previousPrimary) wraps++
            previousPrimary = snap.primaryPhase
        }
        assertTrue("Primary wave must complete full forward cycles", wraps >= 2)
        assertTrue(physics.secondaryPhase != startSecondary)
    }

    @Test
    fun `drag impulse and snap impact excite slosh that damps back to rest`() {
        val physics = BubbleLiquidPhysics()
        physics.onDragImpulse(dxPx = 48f, dyPx = -10f, dtSeconds = 0.016f)
        val afterDrag = physics.step(0.03f)
        assertTrue("Dragging right should tilt water opposite to motion", afterDrag.tiltRadians < -0.01f)
        assertTrue(afterDrag.rippleEnergy > 0.1f)

        physics.onSnapImpact(edgeDirection = 1f)
        val peakSnap = physics.step(0.04f)
        assertTrue(peakSnap.rippleEnergy >= 0.45f)

        var finalSnap = peakSnap
        repeat(240) {
            finalSnap = physics.step(0.025f)
        }
        assertEquals(0f, finalSnap.tiltRadians, 0.005f)
        assertEquals(0f, finalSnap.rippleEnergy, 0.01f)
    }

    @Test
    fun `fill level glides smoothly between calm, drained, and active targets`() {
        val physics = BubbleLiquidPhysics(BubbleLiquidPhysics.CALM_FILL)
        physics.setTargetFill(BubbleLiquidPhysics.DRAINED_FILL)
        repeat(40) { physics.step(0.025f) }
        assertTrue(physics.fillLevel < 0.25f)
        assertTrue(physics.fillLevel >= BubbleLiquidPhysics.MIN_FILL)

        physics.setTargetFill(BubbleLiquidPhysics.ACTIVE_FILL)
        repeat(40) { physics.step(0.025f) }
        assertEquals(BubbleLiquidPhysics.ACTIVE_FILL, physics.fillLevel, 0.01f)
    }

    @Test
    fun `in-place morph starts as the exact bubble orb and expands into the anchored panel without jumping`() {
        val corners = listOf(
            // Top-left bubble + top-left anchored panel
            LiquidAnchor(56f, 116f, 56f) to LiquidPanelRect(12f, 60f, 640f, 880f),
            // Top-right bubble + top-right anchored panel
            LiquidAnchor(1024f, 116f, 56f) to LiquidPanelRect(428f, 60f, 640f, 880f),
            // Bottom-left bubble + bottom-left anchored panel
            LiquidAnchor(56f, 2144f, 56f) to LiquidPanelRect(12f, 1308f, 640f, 880f),
            // Bottom-right bubble + bottom-right anchored panel
            LiquidAnchor(1024f, 2144f, 56f) to LiquidPanelRect(428f, 1308f, 640f, 880f),
        )
        for ((anchor, panel) in corners) {
            val start = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadius, 0f, opening = true)
            assertEquals(anchor.x, start.vessel.centerX, 0.01f)
            assertEquals(anchor.y, start.vessel.centerY, 0.01f)
            assertEquals(anchor.radius * 2f, start.vessel.width, 0.01f)
            assertEquals(anchor.radius * 2f, start.vessel.height, 0.01f)
            assertEquals(anchor.radius, start.vesselCornerRadius, 0.01f)
            assertEquals(0f, start.edgeWobblePx, 0.001f)
            assertEquals(0f, start.panelContentAlpha, 0.001f)
            assertEquals(1f, start.liquidBodyFactor, 0.001f)

            val mid = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadius, 0.35f, opening = true)
            assertTrue("Bubble origin stays inside the expanding vessel", anchor.x >= mid.vessel.left - 1f && anchor.x <= mid.vessel.right + 1f)
            assertTrue("Bubble origin stays inside the expanding vessel", anchor.y >= mid.vessel.top - 1f && anchor.y <= mid.vessel.bottom + 1f)
            assertTrue("Organic contour ripple active mid-expansion", mid.edgeWobblePx > 0.5f)
            assertTrue("Radial water shimmer active mid-expansion", mid.flowIntensity > 0.3f)

            val end = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadius, 1f, opening = true)
            assertEquals(panel.left, end.vessel.left, 0.01f)
            assertEquals(panel.top, end.vessel.top, 0.01f)
            assertEquals(panel.width, end.vessel.width, 0.01f)
            assertEquals(panel.height, end.vessel.height, 0.01f)
            assertEquals(cornerRadius, end.vesselCornerRadius, 0.01f)
            assertEquals(0f, end.edgeWobblePx, 0.001f)
            assertEquals(1f, end.panelContentAlpha, 0.001f)
            assertEquals(1f, end.panelContentScale, 0.001f)
            assertEquals(0f, end.liquidBodyFactor, 0.001f)
            assertEquals(0f, end.liquidRimFactor, 0.001f)
        }
    }

    @Test
    fun `opening cross-fades liquid body inversely with live panel content to avoid darkening flash`() {
        val anchor = LiquidAnchor(1024f, 540f, 56f)
        val panel = LiquidPanelRect(428f, 340f, 640f, 880f)
        for (step in 0..20) {
            val t = step / 20f
            val frame = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadius, t, opening = true)
            assertEquals(1f, frame.panelContentAlpha + frame.liquidBodyFactor, 0.001f)
            assertTrue(frame.vessel.width.isFinite() && frame.vessel.height.isFinite())
        }
    }

    @Test
    fun `closing keeps full liquid body while contracting back into the bubble`() {
        val anchor = LiquidAnchor(56f, 116f, 56f)
        val panel = LiquidPanelRect(12f, 60f, 640f, 880f)
        val closingMid = BubbleLiquidMorph.evaluate(panel, anchor, cornerRadius, 0.45f, opening = false)
        assertEquals(0f, closingMid.panelContentAlpha, 0.001f)
        assertEquals(1f, closingMid.liquidBodyFactor, 0.001f)
        assertTrue(closingMid.vessel.width > anchor.radius * 2f && closingMid.vessel.width < panel.width)
        assertTrue(closingMid.vessel.height > anchor.radius * 2f && closingMid.vessel.height < panel.height)
    }

    @Test
    fun `wave surface math stays finite and bounded around baseY`() {
        for (i in 0..20) {
            val nx = i / 20f
            val y = BubbleWaveMath.surfaceY(
                normalizedX = nx,
                baseY = 50f,
                tiltSlope = 10f,
                amplitude = 4f,
                phase = 1.2f,
                harmonicPhase = 2.4f,
            )
            assertTrue(y.isFinite())
            assertTrue(abs(y - 50f) <= 12f)
        }
    }

    @Test
    fun `non-finite inputs, dt spikes, and extreme drags never poison fluid state`() {
        val physics = BubbleLiquidPhysics()
        physics.setTargetFill(Float.NaN)
        physics.setTargetFill(Float.POSITIVE_INFINITY)
        physics.onDragImpulse(Float.NaN, 10f, 0.016f)
        physics.onDragImpulse(100_000f, -100_000f, 0.0001f)
        physics.onSnapImpact(Float.NaN)
        physics.splash(Float.NaN)
        val afterSpike = physics.step(dtSeconds = 12.5f, calmFactor = Float.NaN)
        val afterNaN = physics.step(dtSeconds = Float.NaN)
        for (snap in listOf(afterSpike, afterNaN)) {
            assertTrue(snap.primaryPhase.isFinite())
            assertTrue(snap.secondaryPhase.isFinite())
            assertTrue(snap.ambientPhase.isFinite())
            assertTrue(snap.fillLevel.isFinite() && snap.fillLevel in BubbleLiquidPhysics.MIN_FILL..BubbleLiquidPhysics.MAX_FILL)
            assertTrue(snap.tiltRadians.isFinite() && abs(snap.tiltRadians) <= 0.401f)
            assertTrue(snap.rippleEnergy.isFinite() && snap.rippleEnergy in 0f..1f)
        }
    }
}
