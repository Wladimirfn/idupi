package com.idupi.app.data.vehicle.nav

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Where the owner asked to go, as resolved by the geocoder. */
data class IduCarRouteDestination(
    val latitude: Double,
    val longitude: Double,
    val label: String,
) {
    fun toPoint(): IduCarRoutePoint = IduCarRoutePoint(latitude, longitude)
}

/** The route currently being driven, with its destination. */
data class IduCarActiveRoute(
    val route: IduCarRoute,
    val destination: IduCarRouteDestination,
    val startedElapsedMillis: Long,
)

/**
 * Own-route guidance: the OSRM route drawn on the mini map and the next-turn
 * readings published as [IduCarNavSource.IDUCAR_ROUTE]. Waze still does the
 * spoken navigation; this is the fallback that works without it.
 *
 * One session at a time. Every position fix updates progress, publishes a
 * reading and, when the car leaves the corridor, re-requests the route at most
 * once every 30 s.
 */
internal object IduCarRouteSession {

    private const val ARRIVAL_STOP_DELAY_MILLIS = 20_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _active = MutableStateFlow<IduCarActiveRoute?>(null)
    val active: StateFlow<IduCarActiveRoute?> = _active.asStateFlow()

    private var generation = 0L
    private var progress: IduCarRouteProgress? = null
    private var lastPoint: IduCarRoutePoint? = null
    private var lastRerouteElapsedMillis: Long? = null
    private var arrivalJob: Job? = null
    private var rerouteJob: Job? = null

    /**
     * Fetches the route from [origin] (or the last known position) to
     * [destination] and becomes the active route. Returns null when there is no
     * origin or OSRM could not answer.
     */
    suspend fun start(
        destination: IduCarRouteDestination,
        origin: IduCarRoutePoint? = lastPoint,
    ): IduCarRoute? = load(destination, origin, resetRerouteThrottle = true)

    private suspend fun load(
        destination: IduCarRouteDestination,
        origin: IduCarRoutePoint?,
        resetRerouteThrottle: Boolean,
    ): IduCarRoute? {
        val from = origin ?: lastPoint ?: return null
        val token = synchronized(this) { generation }
        val route = IduCarRouteClient.fetch(from, destination.toPoint()) ?: return null
        synchronized(this) {
            // A newer start or a stop while OSRM was answering wins.
            if (token != generation) return null
            // A new route supersedes any pending arrival stop.
            generation++
            arrivalJob?.cancel()
            arrivalJob = null
            val carriedThrottle = lastRerouteElapsedMillis.takeUnless { resetRerouteThrottle }
            progress = IduCarRouteProgress(route.steps, route.points, carriedThrottle)
            lastPoint = from
            _active.value = IduCarActiveRoute(
                route = route,
                destination = destination,
                startedElapsedMillis = SystemClock.elapsedRealtime(),
            )
        }
        return route
    }

    /** Feeds one live fix and publishes the next IDUCAR_ROUTE reading. */
    @Synchronized
    fun onLocation(latitude: Double, longitude: Double) {
        lastPoint = IduCarRoutePoint(latitude, longitude)
        val session = _active.value ?: return
        val follower = progress ?: return
        val now = SystemClock.elapsedRealtime()
        val result = follower.update(latitude, longitude, now)

        val step = result.step
        if (step != null) {
            val distance = result.distanceMeters
            if (result.maneuver == IduCarManeuver.ARRIVE &&
                distance != null &&
                distance <= IduCarRouteProgress.ARRIVE_RADIUS_METERS
            ) {
                scheduleArrivalStop()
            } else {
                arrivalJob?.cancel()
                arrivalJob = null
            }
            IduCarNavGuidanceBus.publish(
                IduCarNextTurn(
                    maneuver = result.maneuver,
                    distanceMeters = distance,
                    street = step.name,
                    roundaboutExit = step.exit.takeIf {
                        result.maneuver == IduCarManeuver.ROUNDABOUT
                    },
                    source = IduCarNavSource.IDUCAR_ROUTE,
                    updatedElapsedMillis = now,
                ),
                now,
            )
        }

        if (result.shouldReroute) {
            lastRerouteElapsedMillis = now
            requestReroute(session.destination, latitude, longitude)
        }
    }

    /** Ends the session and withdraws its reading from the bus. */
    @Synchronized
    fun stop() {
        generation++
        arrivalJob?.cancel()
        arrivalJob = null
        rerouteJob?.cancel()
        rerouteJob = null
        progress = null
        lastRerouteElapsedMillis = null
        _active.value = null
        IduCarNavGuidanceBus.clear(
            IduCarNavSource.IDUCAR_ROUTE,
            SystemClock.elapsedRealtime(),
        )
    }

    @Synchronized
    private fun scheduleArrivalStop() {
        if (arrivalJob?.isActive == true) return
        val token = generation
        arrivalJob = scope.launch {
            delay(ARRIVAL_STOP_DELAY_MILLIS)
            synchronized(this@IduCarRouteSession) {
                if (token == generation) stop()
            }
        }
    }

    @Synchronized
    private fun requestReroute(
        destination: IduCarRouteDestination,
        latitude: Double,
        longitude: Double,
    ) {
        if (rerouteJob?.isActive == true) return
        rerouteJob = scope.launch {
            load(
                destination = destination,
                origin = IduCarRoutePoint(latitude, longitude),
                resetRerouteThrottle = false,
            )
        }
    }

    /** Test seam: forgets the session without touching the bus. */
    @Synchronized
    internal fun resetForTest() {
        generation++
        arrivalJob?.cancel()
        arrivalJob = null
        rerouteJob?.cancel()
        rerouteJob = null
        progress = null
        lastPoint = null
        lastRerouteElapsedMillis = null
        _active.value = null
    }
}
