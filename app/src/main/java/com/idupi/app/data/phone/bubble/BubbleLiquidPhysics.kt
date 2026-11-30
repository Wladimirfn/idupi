package com.idupi.app.data.phone.bubble

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin

internal data class LiquidPanelRect(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
) {
    val centerX: Float get() = left + width / 2f
    val centerY: Float get() = top + height / 2f
    val right: Float get() = left + width
    val bottom: Float get() = top + height
}

internal data class LiquidAnchor(
    val x: Float,
    val y: Float,
    val radius: Float,
)

/** Immutable snapshot of the water state inside the collapsed bubble orb. */
internal data class BubbleLiquidSnapshot(
    val primaryPhase: Float,
    val secondaryPhase: Float,
    val ambientPhase: Float,
    val fillLevel: Float,
    val tiltRadians: Float,
    val rippleEnergy: Float,
)

/**
 * Pure fluid dynamics for the water held inside the bubble orb.
 *
 * Waves advance continuously (never reversing into a flat seesaw), while drag
 * velocity, edge snaps, taps, and returning panels excite a damped harmonic
 * oscillator that tilts and ripples the meniscus before settling calmly.
 */
internal class BubbleLiquidPhysics(
    initialFill: Float = CALM_FILL,
) {
    var primaryPhase: Float = 0f
        private set
    var secondaryPhase: Float = 1.9f
        private set
    var ambientPhase: Float = 0.6f
        private set
    var fillLevel: Float = initialFill.coerceIn(MIN_FILL, MAX_FILL)
        private set
    var targetFillLevel: Float = fillLevel
        private set
    var tiltRadians: Float = 0f
        private set
    var tiltVelocity: Float = 0f
        private set
    var rippleEnergy: Float = 0f
        private set

    fun setTargetFill(fill: Float) {
        if (!fill.isFinite()) return
        targetFillLevel = fill.coerceIn(MIN_FILL, MAX_FILL)
    }

    /** Injects subtle liquid inertia while the owner drags the bubble. */
    fun onDragImpulse(dxPx: Float, dyPx: Float, dtSeconds: Float) {
        if (!dxPx.isFinite() || !dyPx.isFinite() || !dtSeconds.isFinite()) return
        val dt = dtSeconds.coerceIn(0.004f, 0.08f)
        val vx = (dxPx / dt).coerceIn(-MAX_DRAG_SPEED_PX, MAX_DRAG_SPEED_PX)
        val vy = (dyPx / dt).coerceIn(-MAX_DRAG_SPEED_PX, MAX_DRAG_SPEED_PX)
        // Moving right pushes the water's inertia toward the left wall (positive tilt).
        tiltVelocity = (tiltVelocity + (-vx / MAX_DRAG_SPEED_PX) * 1.45f).coerceIn(-MAX_TILT_VEL, MAX_TILT_VEL)
        val agitation = ((abs(vx) + abs(vy) * 0.65f) / MAX_DRAG_SPEED_PX).coerceIn(0f, 1f)
        rippleEnergy = maxOf(rippleEnergy, agitation * 0.72f).coerceIn(0f, 1f)
    }

    /** Gentle settling slosh when the bubble snaps to the left (-1) or right (+1) edge. */
    fun onSnapImpact(edgeDirection: Float) {
        if (!edgeDirection.isFinite()) return
        val sign = when {
            edgeDirection > 0f -> 1f
            edgeDirection < 0f -> -1f
            else -> 0f
        }
        if (sign != 0f) {
            tiltVelocity = (tiltVelocity + sign * 2.1f).coerceIn(-MAX_TILT_VEL, MAX_TILT_VEL)
        }
        splash(0.55f)
    }

    /** Excites a gentle surface ripple on tap, new alert arrival, or panel absorption. */
    fun splash(strength: Float) {
        if (!strength.isFinite()) return
        val clamped = strength.coerceIn(0f, 1f)
        rippleEnergy = maxOf(rippleEnergy, clamped).coerceIn(0f, 1f)
        val nudge = (if (tiltRadians >= 0f) -1f else 1f) * clamped * 1.15f
        tiltVelocity = (tiltVelocity + nudge).coerceIn(-MAX_TILT_VEL, MAX_TILT_VEL)
    }

    /** Advances wave clocks, spring slosh, ripple decay, and fill glide by [dtSeconds]. */
    fun step(dtSeconds: Float, calmFactor: Float = 1f): BubbleLiquidSnapshot {
        if (!dtSeconds.isFinite() || dtSeconds <= 0f) return snapshot()
        val dt = dtSeconds.coerceIn(0f, MAX_STEP_SECONDS)
        val pace = (if (calmFactor.isFinite()) calmFactor else 1f).coerceIn(0.25f, 1.5f)
        val energyBoost = 1f + rippleEnergy * 0.85f
        primaryPhase = wrapAngle(primaryPhase + dt * PRIMARY_RAD_PER_SEC * pace * energyBoost)
        secondaryPhase = wrapAngle(secondaryPhase - dt * SECONDARY_RAD_PER_SEC * pace * (0.9f + rippleEnergy * 0.65f))
        ambientPhase = wrapAngle(ambientPhase + dt * AMBIENT_RAD_PER_SEC * pace)

        // Damped harmonic spring for meniscus tilt.
        val accel = -SLOSH_STIFFNESS * tiltRadians - SLOSH_DAMPING * tiltVelocity
        tiltVelocity = (tiltVelocity + accel * dt).coerceIn(-MAX_TILT_VEL, MAX_TILT_VEL)
        tiltRadians = (tiltRadians + tiltVelocity * dt).coerceIn(-MAX_TILT_RAD, MAX_TILT_RAD)
        if (abs(tiltRadians) < 0.0005f && abs(tiltVelocity) < 0.0005f) {
            tiltRadians = 0f
            tiltVelocity = 0f
        }

        // Exponential decay for surface ripple energy and fill glide.
        rippleEnergy *= exp(-RIPPLE_DECAY_RATE * dt)
        if (rippleEnergy < 0.002f) rippleEnergy = 0f

        val fillAlpha = 1f - exp(-FILL_GLIDE_RATE * dt)
        fillLevel = (fillLevel + (targetFillLevel - fillLevel) * fillAlpha).coerceIn(MIN_FILL, MAX_FILL)
        return snapshot()
    }

    fun snapshot(): BubbleLiquidSnapshot = BubbleLiquidSnapshot(
        primaryPhase = primaryPhase,
        secondaryPhase = secondaryPhase,
        ambientPhase = ambientPhase,
        fillLevel = fillLevel,
        tiltRadians = tiltRadians,
        rippleEnergy = rippleEnergy,
    )

    private fun wrapAngle(radians: Float): Float {
        var angle = radians % TWO_PI
        if (angle < 0f) angle += TWO_PI
        return angle
    }

    companion object {
        const val CALM_FILL = 0.47f
        const val ACTIVE_FILL = 0.56f
        const val DRAINED_FILL = 0.18f
        const val MIN_FILL = 0.12f
        const val MAX_FILL = 0.82f

        private const val TWO_PI = (PI * 2.0).toFloat()
        private const val PRIMARY_RAD_PER_SEC = 1.45f
        private const val SECONDARY_RAD_PER_SEC = 1.05f
        private const val AMBIENT_RAD_PER_SEC = 0.52f
        private const val SLOSH_STIFFNESS = 26f
        private const val SLOSH_DAMPING = 4.5f
        private const val RIPPLE_DECAY_RATE = 2.8f
        private const val FILL_GLIDE_RATE = 6.5f
        private const val MAX_TILT_RAD = 0.40f
        private const val MAX_TILT_VEL = 4.2f
        private const val MAX_DRAG_SPEED_PX = 2400f
        private const val MAX_STEP_SECONDS = 0.05f
    }
}

/**
 * Pure geometry and blend weights for a single frame of the in-place liquid
 * expansion transition. [progress] runs `0f` (the exact bubble orb) to `1f`
 * (the anchored floating glass window); closing runs the exact curve in reverse
 * so the window contracts smoothly back into the bubble itself.
 */
internal data class LiquidMorphFrame(
    val progress: Float,
    val originX: Float,
    val originY: Float,
    val vessel: LiquidPanelRect,
    val vesselCornerRadius: Float,
    val edgeWobblePx: Float,
    val wavePhase: Float,
    val flowIntensity: Float,
    val panelContentAlpha: Float,
    val panelContentScale: Float,
    val liquidBodyFactor: Float,
    val liquidRimFactor: Float,
)

internal object BubbleLiquidMorph {

    fun evaluate(
        panel: LiquidPanelRect,
        anchor: LiquidAnchor,
        panelCornerRadius: Float,
        progress: Float,
        opening: Boolean,
    ): LiquidMorphFrame {
        val t = progress.coerceIn(0f, 1f)
        // Edge-by-edge expansion from the bubble's exact circle rect to the anchored panel rect:
        // the corner/edge touching the bubble stays rooted while opposite edges flow smoothly outward.
        val bubbleLeft = anchor.x - anchor.radius
        val bubbleTop = anchor.y - anchor.radius
        val bubbleRight = anchor.x + anchor.radius
        val bubbleBottom = anchor.y + anchor.radius

        val easeX = easeOutQuart(t)
        // Slight vertical phase lag creates a gentle liquid swell rather than rigid uniform scaling.
        val easeY = easeOutCubic(t)
        val left = lerp(bubbleLeft, panel.left, easeX)
        val right = lerp(bubbleRight, panel.right, easeX)
        val top = lerp(bubbleTop, panel.top, easeY)
        val bottom = lerp(bubbleBottom, panel.bottom, easeY)
        val vessel = LiquidPanelRect(
            left = left,
            top = top,
            width = (right - left).coerceAtLeast(1f),
            height = (bottom - top).coerceAtLeast(1f),
        )

        val clampedPanelCorner = panelCornerRadius.coerceIn(0f, min(panel.width, panel.height) / 2f)
        val maxVesselCorner = min(vessel.width, vessel.height) / 2f
        val corner = lerp(anchor.radius, clampedPanelCorner, smoothstep(0.06f, 0.72f, t))
            .coerceIn(0f, maxVesselCorner)

        // Subtle organic surface-tension undulation around the expanding contour; strictly 0 at both ends.
        val wobbleBell = sin(t * PI.toFloat()) * (1f - smoothstep(0.62f, 1f, t))
        val edgeWobblePx = (min(anchor.radius * 0.14f, 5.5f) * wobbleBell).coerceAtLeast(0f)

        // Radial translucent liquid wave propagating outward from the bubble corner as glass settles.
        val flowIntensity = sin((t / 0.94f).coerceIn(0f, 1f) * PI.toFloat()) * (1f - smoothstep(0.68f, 1f, t))
        val wavePhase = t * 6.8f

        val contentAlpha = if (opening) {
            smoothstep(0.38f, 0.84f, t)
        } else {
            0f
        }
        val contentScale = if (opening) {
            lerp(0.95f, 1f, smoothstep(0.28f, 0.92f, t))
        } else {
            1f
        }
        // On open, cross-fade the liquid glass body out inversely as the live panel fades in
        // so combined opacity stays steady with zero darkening flash. On close, keep full glass
        // body as the window contracts back into the bubble orb.
        val bodyFactor = if (opening) {
            (1f - contentAlpha).coerceIn(0f, 1f)
        } else {
            smoothstep(0.0f, 0.08f, t)
        }
        val rimFactor = if (opening) {
            1f - smoothstep(0.84f, 1f, t)
        } else {
            smoothstep(0.0f, 0.10f, t)
        }

        return LiquidMorphFrame(
            progress = t,
            originX = anchor.x,
            originY = anchor.y,
            vessel = vessel,
            vesselCornerRadius = corner,
            edgeWobblePx = edgeWobblePx,
            wavePhase = wavePhase,
            flowIntensity = flowIntensity.coerceIn(0f, 1f),
            panelContentAlpha = contentAlpha,
            panelContentScale = contentScale,
            liquidBodyFactor = bodyFactor,
            liquidRimFactor = rimFactor,
        )
    }

    private fun easeOutCubic(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv
    }

    private fun easeOutQuart(t: Float): Float {
        val inv = 1f - t
        return 1f - inv * inv * inv * inv
    }

    internal fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val u = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return u * u * (3f - 2f * u)
    }

    private fun lerp(start: Float, end: Float, t: Float): Float = start + (end - start) * t
}

/** Helper to sample an analytical wave surface inside the bubble orb for Canvas drawing. */
internal object BubbleWaveMath {
    fun surfaceY(
        normalizedX: Float,
        baseY: Float,
        tiltSlope: Float,
        amplitude: Float,
        phase: Float,
        harmonicPhase: Float,
    ): Float {
        val centered = normalizedX - 0.5f
        val primary = sin((normalizedX * 1.15f * 2f * PI.toFloat()) + phase)
        val secondary = 0.34f * cos((normalizedX * 2.1f * 2f * PI.toFloat()) + harmonicPhase)
        return baseY + centered * tiltSlope + amplitude * (primary + secondary)
    }
}
