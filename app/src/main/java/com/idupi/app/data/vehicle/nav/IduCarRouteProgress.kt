package com.idupi.app.data.vehicle.nav

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** One evaluation of the route from a live position. */
data class IduCarRouteProgressResult(
    val step: IduCarRouteStep?,
    val maneuver: IduCarManeuver,
    val distanceMeters: Int?,
    val offRoute: Boolean,
    val shouldReroute: Boolean,
)

/**
 * Pure route follower: which OSRM step comes next and how far it is.
 *
 * A step is done when the car is within [ARRIVE_RADIUS_METERS] of its maneuver,
 * or once it is visibly behind: the next maneuver is closer and the car is
 * still on the route corridor. Leaving the corridor by more than
 * [OFF_ROUTE_METERS] for [OFF_ROUTE_FIXES] fixes asks for one re-request,
 * throttled to [REROUTE_INTERVAL_MILLIS].
 */
internal class IduCarRouteProgress(
    private val steps: List<IduCarRouteStep>,
    private val routePoints: List<IduCarRoutePoint>,
    initialRerouteElapsedMillis: Long? = null,
) {

    /** Index of the next upcoming step, already skipping the departure marker. */
    var stepIndex: Int = firstManeuverIndex()
        private set

    var consecutiveOffRouteFixes: Int = 0
        private set

    var lastRerouteElapsedMillis: Long? = initialRerouteElapsedMillis
        private set

    fun update(latitude: Double, longitude: Double, nowElapsedMillis: Long): IduCarRouteProgressResult {
        if (steps.isEmpty()) {
            return IduCarRouteProgressResult(
                step = null,
                maneuver = IduCarManeuver.UNKNOWN,
                distanceMeters = null,
                offRoute = false,
                shouldReroute = false,
            )
        }

        var guard = 0
        while (stepIndex < steps.lastIndex && guard++ < steps.size) {
            val current = steps[stepIndex]
            val next = steps[stepIndex + 1]
            val toCurrent = IduCarRouteGeometry.distanceMeters(
                latitude, longitude, current.latitude, current.longitude,
            )
            val toNext = IduCarRouteGeometry.distanceMeters(
                latitude, longitude, next.latitude, next.longitude,
            )
            val onCorridor = isOnRoute(latitude, longitude)
            val reached = toCurrent <= ADVANCE_RADIUS_METERS
            val passed = toNext < toCurrent && onCorridor
            if (reached || passed) {
                stepIndex++
            } else {
                break
            }
        }

        val step = steps[stepIndex]
        val distance = IduCarRouteGeometry.distanceMeters(
            latitude, longitude, step.latitude, step.longitude,
        ).roundToInt()

        val offRouteDistance = IduCarRouteGeometry.distanceToPolylineMeters(
            routePoints, latitude, longitude,
        )
        if (offRouteDistance != null && offRouteDistance > OFF_ROUTE_METERS) {
            consecutiveOffRouteFixes++
        } else {
            consecutiveOffRouteFixes = 0
        }
        val offRoute = consecutiveOffRouteFixes >= OFF_ROUTE_FIXES
        val previousReroute = lastRerouteElapsedMillis
        val shouldReroute = offRoute && (
            previousReroute == null || nowElapsedMillis - previousReroute >= REROUTE_INTERVAL_MILLIS
            )
        if (shouldReroute) lastRerouteElapsedMillis = nowElapsedMillis

        return IduCarRouteProgressResult(
            step = step,
            maneuver = IduCarManeuverMapping.map(step),
            distanceMeters = distance,
            offRoute = offRoute,
            shouldReroute = shouldReroute,
        )
    }

    private fun isOnRoute(latitude: Double, longitude: Double): Boolean {
        val distance = IduCarRouteGeometry.distanceToPolylineMeters(routePoints, latitude, longitude)
            ?: return true
        return distance <= ON_ROUTE_CORRIDOR_METERS
    }

    /** Skips the OSRM departure step: it is where the car already is. */
    private fun firstManeuverIndex(): Int {
        val index = steps.indexOfFirst { !it.type.equals("depart", ignoreCase = true) }
        return if (index >= 0) index else 0
    }

    companion object {
        const val ADVANCE_RADIUS_METERS = 25.0
        const val ON_ROUTE_CORRIDOR_METERS = 40.0
        const val OFF_ROUTE_METERS = 80.0
        const val OFF_ROUTE_FIXES = 3
        const val REROUTE_INTERVAL_MILLIS = 30_000L
        const val ARRIVE_RADIUS_METERS = 30
    }
}

/** Distance helpers shared by the route follower; no Android types. */
internal object IduCarRouteGeometry {

    private const val EARTH_RADIUS_M = 6_371_000.0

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

    /**
     * Shortest distance from a point to the route polyline, or null when there
     * is no usable polyline (fewer than two points).
     */
    fun distanceToPolylineMeters(
        points: List<IduCarRoutePoint>,
        latitude: Double,
        longitude: Double,
    ): Double? {
        if (points.size < 2) return null
        val originLat = Math.toRadians(latitude)
        val metresPerDegreeLat = EARTH_RADIUS_M * Math.PI / 180.0
        val metresPerDegreeLon = metresPerDegreeLat * cos(originLat)
        var best = Double.MAX_VALUE
        for (i in 0 until points.lastIndex) {
            val a = points[i]
            val b = points[i + 1]
            val ax = (a.longitude - longitude) * metresPerDegreeLon
            val ay = (a.latitude - latitude) * metresPerDegreeLat
            val bx = (b.longitude - longitude) * metresPerDegreeLon
            val by = (b.latitude - latitude) * metresPerDegreeLat
            best = min(best, distanceToSegment(0.0, 0.0, ax, ay, bx, by))
        }
        return best
    }

    private fun distanceToSegment(
        px: Double,
        py: Double,
        ax: Double,
        ay: Double,
        bx: Double,
        by: Double,
    ): Double {
        val dx = bx - ax
        val dy = by - ay
        val lengthSquared = dx * dx + dy * dy
        if (lengthSquared <= 0.0) {
            val x = px - ax
            val y = py - ay
            return sqrt(x * x + y * y)
        }
        val t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / lengthSquared))
        val x = px - (ax + t * dx)
        val y = py - (ay + t * dy)
        return sqrt(x * x + y * y)
    }
}
