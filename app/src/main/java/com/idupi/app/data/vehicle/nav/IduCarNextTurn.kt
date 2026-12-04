package com.idupi.app.data.vehicle.nav

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The turn shapes the rally arrow can draw. */
enum class IduCarManeuver {
    STRAIGHT,
    SLIGHT_LEFT,
    LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    RIGHT,
    SHARP_RIGHT,
    U_TURN,
    ROUNDABOUT,
    MERGE,
    FORK_LEFT,
    FORK_RIGHT,
    ARRIVE,
    UNKNOWN,
}

/** Who produced a next-turn reading. */
enum class IduCarNavSource {
    /** Parsed from Waze's navigation notification. */
    WAZE,

    /** Parsed from Google Maps' navigation notification. */
    GOOGLE_MAPS,

    /** IDUCar's own OSM route (OSRM steps), with no live traffic. */
    IDUCAR_ROUTE,
}

/**
 * One "next turn" reading for the rally arrow.
 *
 * [updatedElapsedMillis] is `SystemClock.elapsedRealtime()` when the reading
 * arrived, so freshness never depends on a wall clock.
 */
data class IduCarNextTurn(
    val maneuver: IduCarManeuver,
    val distanceMeters: Int?,
    val street: String?,
    val roundaboutExit: Int? = null,
    val source: IduCarNavSource,
    val updatedElapsedMillis: Long,
)

/**
 * The single "next turn" source the cockpit reads.
 *
 * A navigation app (Waze or Google Maps) wins over IDUCar's own route while its
 * reading is fresh, because it has live traffic. When it goes stale or its
 * notification is removed, the own route takes over again.
 */
object IduCarNavGuidanceBus {

    /** A notification reading older than this no longer hides the own route. */
    const val APP_FRESH_MS = 20_000L

    private val readings = mutableMapOf<IduCarNavSource, IduCarNextTurn>()
    private val mutableCurrent = MutableStateFlow<IduCarNextTurn?>(null)
    val current: StateFlow<IduCarNextTurn?> = mutableCurrent.asStateFlow()

    @Synchronized
    fun publish(turn: IduCarNextTurn, nowElapsedMillis: Long = turn.updatedElapsedMillis) {
        readings[turn.source] = turn
        mutableCurrent.value = select(readings.values, nowElapsedMillis)
    }

    @Synchronized
    fun clear(source: IduCarNavSource, nowElapsedMillis: Long) {
        readings.remove(source)
        mutableCurrent.value = select(readings.values, nowElapsedMillis)
    }

    /** Re-evaluates freshness; call it from a ticker while the cockpit is shown. */
    @Synchronized
    fun refresh(nowElapsedMillis: Long) {
        mutableCurrent.value = select(readings.values, nowElapsedMillis)
    }

    @Synchronized
    internal fun resetForTest() {
        readings.clear()
        mutableCurrent.value = null
    }

    internal fun select(
        candidates: Collection<IduCarNextTurn>,
        nowElapsedMillis: Long,
    ): IduCarNextTurn? {
        val freshApp = candidates
            .filter { it.source != IduCarNavSource.IDUCAR_ROUTE }
            .filter { nowElapsedMillis - it.updatedElapsedMillis <= APP_FRESH_MS }
            .maxByOrNull { it.updatedElapsedMillis }
        return freshApp ?: candidates.firstOrNull { it.source == IduCarNavSource.IDUCAR_ROUTE }
    }
}
