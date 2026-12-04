package com.idupi.app.ui.iducar.model

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pure maths for the R5 driving scene: the parked/moving state machine, the
 * camera blend, the road scroll and the chase framing.
 *
 * The render thread only feeds this a speed and a frame duration; everything
 * here runs on the JVM and is covered by unit tests. Positions are in model
 * space: the car is centred on the origin, its wheels rest on y = 0 and its
 * length runs along Z.
 */
internal object IduCarDriveScene {

    enum class Mode { PARKED, MOVING }

    /** Speed at which the stage leaves the turntable, in km/h. */
    const val MOVE_ENTER_KMH = 1.5f

    /** Speed below which the stage returns to the turntable, in km/h. */
    const val MOVE_EXIT_KMH = 0.5f

    /** Camera and turntable transition duration, in seconds. */
    const val TRANSITION_SECONDS = 1.2f

    /** Distance from the car to the chase camera, in car lengths. */
    private const val CHASE_RADIUS = 1.90f

    /** Height of the chase camera, in car lengths. */
    private const val CHASE_HEIGHT = 0.72f

    /** How far ahead of the car the chase camera aims, in car lengths. */
    private const val CHASE_TARGET_AHEAD = 1.20f

    /** Height of the chase aim point, in car lengths. */
    private const val CHASE_TARGET_Y = 0.02f

    private const val TIE_EPSILON = 1e-4f

    /** Six floats: where the camera is and what it looks at. */
    data class Framing(
        val eyeX: Float,
        val eyeY: Float,
        val eyeZ: Float,
        val targetX: Float,
        val targetY: Float,
        val targetZ: Float,
    )

    /**
     * Parked below [MOVE_ENTER_KMH], moving above it, and between the two the
     * previous mode sticks, so a speed hovering around 1 km/h does not flicker.
     * The 1 km/h knot the cockpit speaks about sits inside that band.
     */
    fun mode(previous: Mode, speedKmh: Float): Mode {
        val speed = sanitizeSpeed(speedKmh)
        return when (previous) {
            Mode.PARKED -> if (speed > MOVE_ENTER_KMH) Mode.MOVING else Mode.PARKED
            Mode.MOVING -> if (speed > MOVE_EXIT_KMH) Mode.MOVING else Mode.PARKED
        }
    }

    /** Speed with the sign removed; NaN and infinity count as stopped. */
    fun sanitizeSpeed(speedKmh: Float): Float =
        if (speedKmh.isFinite()) abs(speedKmh) else 0f

    /** The blend a mode is heading to: 1 while moving, 0 while parked. */
    fun blendTarget(mode: Mode): Float = if (mode == Mode.MOVING) 1f else 0f

    /**
     * Advances the 0..1 transition blend by [dtSeconds], never past the target
     * and never overshooting, so it lands exactly on 0 or 1 after
     * [TRANSITION_SECONDS].
     */
    fun advanceBlend(blend: Float, target: Float, dtSeconds: Float): Float {
        val step = dtSeconds.coerceAtLeast(0f) / TRANSITION_SECONDS
        val from = blend.coerceIn(0f, 1f)
        val to = target.coerceIn(0f, 1f)
        return if (from < to) {
            (from + step).coerceAtMost(to)
        } else {
            (from - step).coerceAtLeast(to)
        }
    }

    /** Smoothstep, so the camera eases in and out instead of starting abruptly. */
    fun ease(blend: Float): Float {
        val t = blend.coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * Distance the lane dashes travel along the road, wrapped at [period] so
     * the repeated quads can be translated and wrapped without a jump. Grows
     * with speed: the road scrolls as fast as the car would move.
     */
    fun dashOffset(previous: Float, speedKmh: Float, dtSeconds: Float, period: Float): Float {
        if (!period.isFinite() || period <= 0f) return 0f
        val start = if (previous.isFinite()) previous else 0f
        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0f, 1f) else 0f
        val metres = sanitizeSpeed(speedKmh) / 3.6f * dt
        return positiveModulo(start + metres, period)
    }

    /** Angle wrapped into [-180, 180). */
    fun shortestAngle(degrees: Float): Float {
        if (!degrees.isFinite()) return 0f
        val wrapped = positiveModulo(degrees, 360f)
        return if (wrapped >= 180f) wrapped - 360f else wrapped
    }

    /**
     * Turntable angle handed to the pivot. At rest it is the parked angle
     * itself (or the angle the owner dragged it to); while easing into the
     * driving view it converges to 0, so the car squares up with its back to
     * the camera. With R8 the angle no longer advances on its own: parked, the
     * car only turns when the owner drags it.
     */
    fun turntableCarAngle(turntableDegrees: Float, easedBlend: Float): Float =
        shortestAngle(turntableDegrees) * (1f - easedBlend.coerceIn(0f, 1f))

    /**
     * Turntable angle of the parked resting pose: a side profile of the
     * driver-side flank.
     *
     * The parked camera sits at `atan2(eyeX, eyeZ)` around +Z (about 28 degrees
     * with the studio framing below). A car whose nose points at +Z with +Y up
     * has its right side at +X (`right = up x forward`), so its left, driver
     * side is -X for a left-hand-drive car. Turning the car to that azimuth
     * plus 90 degrees puts the -X flank square to the camera: the chosen R8
     * side view is about 118 degrees (or 298 on the turntable). A model whose
     * nose points at -Z gets 180 degrees added, which shows the same physical
     * flank, about -62 degrees.
     *
     * If an imported model is mirrored along X, flip the sign of [forwardSign]
     * at the call site; everything else stays the same.
     */
    fun parkedCarAngle(forwardSign: Float): Float {
        val parked = parkedFraming(1f, 1f)
        val cameraAzimuth = Math.toDegrees(atan2(parked.eyeX.toDouble(), parked.eyeZ.toDouble()))
            .toFloat()
        val flip = if (forwardSign >= 0f) 0f else 180f
        return shortestAngle(cameraAzimuth + 90f + flip)
    }

    /**
     * Azimuth of the chase camera: the car must be seen from behind, so it is
     * the side opposite to the direction the model's nose points at.
     */
    fun chaseAzimuth(forwardSign: Float): Float = if (forwardSign >= 0f) 180f else 0f

    /** The framing the stage keeps while parked (and the turntable spin). */
    fun parkedFraming(length: Float, height: Float): Framing = Framing(
        eyeX = length * 0.66f,
        eyeY = height * 0.75f + length * 0.23f,
        eyeZ = length * 1.24f,
        targetX = 0f,
        targetY = -height * 0.12f,
        targetZ = 0f,
    )

    /**
     * Rear chase framing: above and behind the car, looking forward over its
     * roof, with the car in the lower-middle of the frame. [azimuthDegrees] is
     * the angle of the camera around the car (0 = +Z, 180 = -Z); the aim point
     * sits ahead of the car along the same axis.
     */
    fun chaseFraming(length: Float, azimuthDegrees: Float): Framing {
        val radians = Math.toRadians(azimuthDegrees.toDouble())
        val sin = sin(radians).toFloat()
        val cos = cos(radians).toFloat()
        return Framing(
            eyeX = length * CHASE_RADIUS * sin,
            eyeY = length * CHASE_HEIGHT,
            eyeZ = length * CHASE_RADIUS * cos,
            targetX = -length * CHASE_TARGET_AHEAD * sin,
            targetY = length * CHASE_TARGET_Y,
            targetZ = -length * CHASE_TARGET_AHEAD * cos,
        )
    }

    /**
     * Blended framing for [blend] in 0..1 (raw, eased here). At 0 it is exactly
     * the parked framing and at 1 exactly the chase framing; in between the
     * camera travels around the car on an arc, so it sweeps past the body
     * instead of cutting through it.
     */
    fun framing(
        blend: Float,
        length: Float,
        height: Float,
        chaseAzimuthDegrees: Float,
    ): Framing {
        val parked = parkedFraming(length, height)
        val t = ease(blend)
        if (t <= 0f) return parked
        val chase = chaseFraming(length, chaseAzimuthDegrees)
        if (t >= 1f) return chase

        val parkedRadius = hypot(parked.eyeX, parked.eyeZ)
        val chaseRadius = hypot(chase.eyeX, chase.eyeZ)
        val parkedAzimuth = azimuthOf(parked.eyeX, parked.eyeZ)
        val chaseAzimuth = azimuthOf(chase.eyeX, chase.eyeZ)
        val radius = lerp(parkedRadius, chaseRadius, t)
        val azimuth = parkedAzimuth + shortestAngle(chaseAzimuth - parkedAzimuth) * t
        val radians = Math.toRadians(azimuth.toDouble())
        return Framing(
            eyeX = (radius * sin(radians)).toFloat(),
            eyeY = lerp(parked.eyeY, chase.eyeY, t),
            eyeZ = (radius * cos(radians)).toFloat(),
            targetX = lerp(parked.targetX, chase.targetX, t),
            targetY = lerp(parked.targetY, chase.targetY, t),
            targetZ = lerp(parked.targetZ, chase.targetZ, t),
        )
    }

    /**
     * Which way the imported model's nose points along Z, from a feature that
     * only exists at the front (the head lamps, or the front wheels when the
     * lamps are unnamed). +1 when the nose is at +Z. A model with no usable
     * feature keeps +1, so the chase view still has a defined side.
     */
    fun forwardSign(centreZ: Float, featureZs: List<Float>): Float {
        val usable = featureZs.filter { it.isFinite() }
        if (usable.isEmpty()) return 1f
        val mean = usable.sum() / usable.size
        val delta = mean - centreZ
        val scale = 1f.coerceAtLeast(abs(centreZ))
        return when {
            delta > TIE_EPSILON * scale -> 1f
            delta < -TIE_EPSILON * scale -> -1f
            else -> 1f
        }
    }

    private fun azimuthOf(x: Float, z: Float): Float =
        Math.toDegrees(atan2(x.toDouble(), z.toDouble())).toFloat()

    private fun lerp(from: Float, to: Float, t: Float): Float = from + (to - from) * t

    private fun positiveModulo(value: Float, period: Float): Float {
        val remainder = value % period
        return if (remainder < 0f) remainder + period else remainder
    }
}
