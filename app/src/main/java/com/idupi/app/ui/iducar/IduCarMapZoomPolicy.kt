package com.idupi.app.ui.iducar

/**
 * R9f auto-zoom state. [streetsZoomed] is the hysteresis memory: once the car
 * has really been moving, a short slowdown does not bounce the map back out.
 */
internal data class IduCarMapZoomState(
    val streetsZoomed: Boolean = false,
    val fastSinceElapsedMs: Long? = null,
    val slowSinceElapsedMs: Long? = null,
    val routeActive: Boolean = false,
)

/**
 * R9f auto zoom for the mini map. The car starts zoomed in only after moving
 * above [DRIVE_SPEED_KMH] for [DRIVE_HOLD_MS], so a single GPS jump or a slow
 * crawl never changes the map. It returns to the normal view when the car has
 * stayed at or below [PARKED_SPEED_KMH] for [PARKED_HOLD_MS] or when the own
 * route ends. Speeds between both thresholds keep the current zoom, which is
 * the hysteresis that prevents flapping.
 *
 * Unknown speed readings freeze the decision instead of counting as parked.
 */
internal object IduCarMapZoomPolicy {

    const val DRIVE_SPEED_KMH = 8f
    const val PARKED_SPEED_KMH = 3f
    const val DRIVE_HOLD_MS = 2_000L
    const val PARKED_HOLD_MS = 8_000L

    /** No route: the overview the map opens with. */
    const val NORMAL_ZOOM = IduCarMiniMapPolicy.DEFAULT_ZOOM

    /** Streets visible while the car is moving. */
    const val STREETS_ZOOM = 17

    fun zoomFor(state: IduCarMapZoomState): Int =
        if (state.streetsZoomed) STREETS_ZOOM else NORMAL_ZOOM

    fun step(
        state: IduCarMapZoomState,
        nowElapsedMs: Long,
        speedKmh: Float?,
        routeActive: Boolean,
    ): IduCarMapZoomState {
        val speed = speedKmh?.takeIf { it.isFinite() && it >= 0f }
        val routeEnded = state.routeActive && !routeActive

        if (state.streetsZoomed) {
            if (routeEnded) {
                return IduCarMapZoomState(streetsZoomed = false, routeActive = routeActive)
            }
            val slow = speed != null && speed <= PARKED_SPEED_KMH
            val slowSince = if (slow) {
                heldSince(state.slowSinceElapsedMs, nowElapsedMs)
            } else {
                null
            }
            val parkedLongEnough = slowSince != null &&
                nowElapsedMs - slowSince >= PARKED_HOLD_MS
            if (parkedLongEnough) {
                return IduCarMapZoomState(streetsZoomed = false, routeActive = routeActive)
            }
            return state.copy(slowSinceElapsedMs = slowSince, routeActive = routeActive)
        }

        val fast = speed != null && speed > DRIVE_SPEED_KMH
        val fastSince = if (fast) {
            heldSince(state.fastSinceElapsedMs, nowElapsedMs)
        } else {
            null
        }
        val driveLongEnough = fastSince != null &&
            nowElapsedMs - fastSince >= DRIVE_HOLD_MS
        return IduCarMapZoomState(
            streetsZoomed = driveLongEnough,
            fastSinceElapsedMs = if (driveLongEnough) null else fastSince,
            slowSinceElapsedMs = null,
            routeActive = routeActive,
        )
    }

    private fun heldSince(previous: Long?, nowElapsedMs: Long): Long =
        if (previous == null || previous > nowElapsedMs) nowElapsedMs else previous
}
