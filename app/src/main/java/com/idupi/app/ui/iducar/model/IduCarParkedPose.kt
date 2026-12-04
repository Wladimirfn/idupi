package com.idupi.app.ui.iducar.model

import kotlin.math.abs
import kotlin.math.exp

/**
 * R8 parked car pose: the drag-to-angle maths and the short release inertia.
 *
 * R8 removed the automatic turntable spin. Parked, the car rests on its driver
 * side and only moves when the owner drags it horizontally. This object is pure
 * Kotlin so the feel (0.4 degrees per pixel, inertia gone in under 600 ms) is
 * covered by JVM tests without a device.
 */
internal object IduCarParkedPose {

    /** Degrees the car turns per dragged pixel, around its vertical axis. */
    const val DEGREES_PER_PIXEL = 0.4f

    /** Below this angular speed the release inertia snaps to a stop. */
    const val INERTIA_STOP_DPS = 8f

    /** A flick cannot spin the car faster than this. */
    const val MAX_INERTIA_DPS = 540f

    /**
     * Time constant of the exponential decay, in seconds. With the owner's
     * 600 ms budget the worst case (a full-speed flick) stops in about 0.47 s.
     */
    private const val INERTIA_TIME_CONSTANT_SECONDS = 0.11f

    /** One step of a free spin: the new angle and the remaining angular speed. */
    data class Spin(
        val angleDegrees: Float,
        val velocityDps: Float,
    )

    /**
     * Applies a horizontal drag to the parked angle. Dragging right (+dx)
     * moves the visible flank to the right, as if the owner were spinning the
     * turntable with a finger.
     */
    fun drag(angleDegrees: Float, deltaXPx: Float): Float {
        if (!deltaXPx.isFinite()) return IduCarDriveScene.shortestAngle(angleDegrees)
        if (!angleDegrees.isFinite()) return IduCarDriveScene.shortestAngle(deltaXPx * DEGREES_PER_PIXEL)
        return IduCarDriveScene.shortestAngle(angleDegrees + deltaXPx * DEGREES_PER_PIXEL)
    }

    /** Clamps a release velocity so a very fast flick stays controllable. */
    fun inertia(velocityDps: Float): Float {
        if (!velocityDps.isFinite()) return 0f
        return velocityDps.coerceIn(-MAX_INERTIA_DPS, MAX_INERTIA_DPS)
    }

    /**
     * Advances a free spin by [dtSeconds]. The angle travels on the shortest
     * arc and the velocity decays exponentially until it snaps to zero, so the
     * pacer can go idle as soon as the returned velocity is 0.
     */
    fun advance(angleDegrees: Float, velocityDps: Float, dtSeconds: Float): Spin {
        val dt = if (dtSeconds.isFinite()) dtSeconds.coerceIn(0f, 0.1f) else 0f
        val startAngle = IduCarDriveScene.shortestAngle(angleDegrees)
        val velocity = if (velocityDps.isFinite()) velocityDps else 0f
        if (dt <= 0f || velocity == 0f) return Spin(startAngle, velocity)
        val decayed = velocity * exp(-dt / INERTIA_TIME_CONSTANT_SECONDS).toFloat()
        val next = if (abs(decayed) < INERTIA_STOP_DPS) 0f else decayed
        // Average speed over the step keeps the travelled arc honest at 30 fps.
        val travelled = (velocity + next) * 0.5f * dt
        return Spin(IduCarDriveScene.shortestAngle(startAngle + travelled), next)
    }
}
