package com.idupi.app.ui.iducar

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * How much location access the mini map has. Fine (precise) is the goal; the
 * map is still usable with coarse fixes and shows a hint to upgrade.
 */
internal enum class IduCarMiniMapAccess {
    PRECISE,
    COARSE_ONLY,
    MISSING,
}

/**
 * Pure rules for the R6 mini map: permission state, the driver-safety
 * interaction gate, and the heading math. Kept free of Android types so it can
 * be covered by plain JVM tests.
 */
internal object IduCarMiniMapPolicy {

    /** Same threshold as [DrivingStatePolicy]: above it the car is moving. */
    const val MOVING_THRESHOLD_KMH = 5f

    /** A car driving slower than this has no reliable GPS bearing. */
    const val BEARING_MIN_SPEED_KMH = 2f

    /** A move shorter than this keeps the previous heading (GPS jitter). */
    const val BEARING_MIN_DISTANCE_M = 3.0

    /**
     * R9f: the resting overview. The auto zoom moves to
     * [IduCarMapZoomPolicy.STREETS_ZOOM] only while the car is moving.
     */
    const val DEFAULT_ZOOM = 15
    const val MAX_ZOOM = 19

    /** R8: the WebView gets at most one position push per second. */
    const val POSITION_MIN_INTERVAL_MS = 1_000L

    /** R9f: wait for the focus animation to settle before measuring the map. */
    const val RESIZE_SETTLE_MS = 350L

    /** R8: while parked, the map only redraws after the car really moved. */
    const val POSITION_MIN_DISTANCE_M = 5.0

    /** Earth radius in metres, for the fix-to-fix distance. */
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun access(fineGranted: Boolean, coarseGranted: Boolean): IduCarMiniMapAccess = when {
        fineGranted -> IduCarMiniMapAccess.PRECISE
        coarseGranted -> IduCarMiniMapAccess.COARSE_ONLY
        else -> IduCarMiniMapAccess.MISSING
    }

    /** The map asks for location the first time it appears without a grant. */
    fun shouldRequestOnFirstShow(access: IduCarMiniMapAccess): Boolean =
        access == IduCarMiniMapAccess.MISSING

    /**
     * Driver safety: a valid speed above [MOVING_THRESHOLD_KMH], or a car that
     * already reports [IduCarDrivingState.Moving], makes the map view-only.
     */
    fun isMoving(speedKmh: Float?, drivingState: IduCarDrivingState?): Boolean {
        val speed = speedKmh?.takeIf { it.isFinite() && it >= 0f }
        if (speed != null && speed > MOVING_THRESHOLD_KMH) return true
        return drivingState is IduCarDrivingState.Moving
    }

    /** Gestures are allowed only while the car is parked (or unknown/stopped). */
    fun isInteractive(speedKmh: Float?, drivingState: IduCarDrivingState?): Boolean =
        !isMoving(speedKmh, drivingState)

    /** Initial compass bearing from one fix to the next, 0..360 degrees. */
    fun bearingBetween(
        fromLatitude: Double,
        fromLongitude: Double,
        toLatitude: Double,
        toLongitude: Double,
    ): Float {
        val phi1 = Math.toRadians(fromLatitude)
        val phi2 = Math.toRadians(toLatitude)
        val deltaLon = Math.toRadians(toLongitude - fromLongitude)
        val y = sin(deltaLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(deltaLon)
        return normalizeDegrees(Math.toDegrees(atan2(y, x)).toFloat())
    }

    /**
     * Picks the arrow heading: the GPS bearing wins only when the car is really
     * moving (a parked fix reports a random bearing); otherwise the computed
     * fix-to-fix bearing is used.
     */
    fun resolveHeading(
        locationBearingDeg: Float?,
        computedBearingDeg: Float?,
        speedKmh: Float?,
    ): Float? {
        val speed = speedKmh?.takeIf { it.isFinite() && it >= 0f }
        val reported = locationBearingDeg?.takeIf { it.isFinite() }
        if (reported != null && speed != null && speed > BEARING_MIN_SPEED_KMH) {
            return normalizeDegrees(reported)
        }
        return computedBearingDeg?.takeIf { it.isFinite() }?.let(::normalizeDegrees)
    }

    fun normalizeDegrees(value: Float): Float {
        val wrapped = value % 360f
        return if (wrapped < 0f) wrapped + 360f else wrapped
    }

    fun distanceMeters(
        fromLatitude: Double,
        fromLongitude: Double,
        toLatitude: Double,
        toLongitude: Double,
    ): Double {
        val phi1 = Math.toRadians(fromLatitude)
        val phi2 = Math.toRadians(toLatitude)
        val deltaPhi = Math.toRadians(toLatitude - fromLatitude)
        val deltaLon = Math.toRadians(toLongitude - fromLongitude)
        val a = sin(deltaPhi / 2).let { it * it } +
            cos(phi1) * cos(phi2) * sin(deltaLon / 2).let { it * it }
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** A fix is usable for the map when it is finite and inside the globe. */
    fun isValidFix(latitude: Double?, longitude: Double?): Boolean {
        if (latitude == null || longitude == null) return false
        if (!latitude.isFinite() || !longitude.isFinite()) return false
        return abs(latitude) <= 90.0 && abs(longitude) <= 180.0
    }

    /**
     * R8 throttle for the JavaScript position push. The WebView is the second
     * most expensive piece of the parked cockpit, so:
     *  - the first fix always pushes (the map has to open on the car);
     *  - one push per second at most, hard cap;
     *  - while moving, every allowed push follows the car;
     *  - while parked, a push only happens after the car moved 5 m, so GPS
     *    jitter does not keep Leaflet redrawing a static map.
     *
     * [lastPushElapsedMs] is null when nothing was pushed yet;
     * [distanceSinceLastPushM] is NaN or infinite when it cannot be computed.
     */
    fun shouldPushPosition(
        lastPushElapsedMs: Long?,
        nowElapsedMs: Long,
        distanceSinceLastPushM: Double,
        moving: Boolean,
    ): Boolean {
        val last = lastPushElapsedMs ?: return true
        val elapsed = nowElapsedMs - last
        // A clock reset must not block the map forever.
        if (elapsed < 0L) return true
        if (elapsed < POSITION_MIN_INTERVAL_MS) return false
        if (moving) return true
        return distanceSinceLastPushM.isFinite() && distanceSinceLastPushM >= POSITION_MIN_DISTANCE_M
    }
}
