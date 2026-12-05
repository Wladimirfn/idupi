package com.idupi.app.ui.iducar

/**
 * R9g this-drive accumulator: the cockpit remembers where the car was at the
 * previous GPS fix and how far it has travelled since the projection started.
 * The state is pure data so the step rules are covered by JVM tests.
 */
internal data class IduCarTripState(
    val startElapsedMs: Long? = null,
    val lastPoint: IduCarMiniMapPoint? = null,
    val lastFixElapsedMs: Long? = null,
    val distanceMeters: Double = 0.0,
)

/**
 * R9g pure trip accumulation from the GPS fixes the cockpit already receives:
 *
 * - the trip starts when the cockpit becomes visible;
 * - a fix adds the distance from the previous one when the gap is believable
 *   ([MAX_FIX_GAP_MS]) and the move is neither GPS jitter ([MIN_STEP_METERS])
 *   nor a teleport ([MAX_STEP_METERS]);
 * - an invalid fix changes nothing;
 * - the elapsed time keeps running without fixes, so a tunnel does not reset
 *   the trip.
 */
internal object IduCarTripPolicy {

    /** A longer gap between fixes is not a continuous drive segment. */
    const val MAX_FIX_GAP_MS = 15_000L

    /** Moves below this are GPS drift while the car stands still. */
    const val MIN_STEP_METERS = 3.0

    /** 2 km between two fixes is impossible at road speed; do not count it. */
    const val MAX_STEP_METERS = 2_000.0

    fun start(nowElapsedMs: Long): IduCarTripState = IduCarTripState(
        startElapsedMs = nowElapsedMs,
    )

    fun onFix(
        state: IduCarTripState,
        point: IduCarMiniMapPoint,
        nowElapsedMs: Long,
    ): IduCarTripState {
        val start = state.startElapsedMs ?: nowElapsedMs
        if (!IduCarMiniMapPolicy.isValidFix(point.latitude, point.longitude)) {
            return state.copy(startElapsedMs = start)
        }
        val previous = state.lastPoint
        val previousElapsed = state.lastFixElapsedMs
        val stepMeters = if (previous != null && previousElapsed != null) {
            val gap = nowElapsedMs - previousElapsed
            if (gap in 0L..MAX_FIX_GAP_MS) {
                val meters = IduCarMiniMapPolicy.distanceMeters(
                    previous.latitude,
                    previous.longitude,
                    point.latitude,
                    point.longitude,
                )
                meters.takeIf { it in MIN_STEP_METERS..MAX_STEP_METERS }
            } else {
                null
            }
        } else {
            null
        }
        return IduCarTripState(
            startElapsedMs = start,
            lastPoint = point,
            lastFixElapsedMs = nowElapsedMs,
            distanceMeters = state.distanceMeters + (stepMeters ?: 0.0),
        )
    }

    fun durationMillis(state: IduCarTripState, nowElapsedMs: Long): Long? =
        state.startElapsedMs?.let { start -> (nowElapsedMs - start).coerceAtLeast(0L) }
}
