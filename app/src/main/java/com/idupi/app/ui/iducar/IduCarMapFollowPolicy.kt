package com.idupi.app.ui.iducar

/**
 * R9g follow state of the focused map. [following] is true while the map keeps
 * the car centred; a manual pan or zoom turns it off and remembers when that
 * happened, so the idle recenter can measure the wait.
 */
internal data class IduCarMapFollowState(
    val following: Boolean = true,
    val lastInteractionElapsedMs: Long? = null,
)

/** One follow tick: the new state, and whether the map must recenter now. */
internal data class IduCarMapFollowDecision(
    val state: IduCarMapFollowState,
    val recenter: Boolean,
)

/**
 * R9g pure follow/recenter rules for the interactive focus map.
 *
 * A manual pan or zoom pauses position-follow and the auto zoom; the recenter
 * control resumes both. While the car is moving, [AUTO_RECENTER_IDLE_MS]
 * without a map gesture recenters by itself, so the owner never loses the car
 * because of a forgotten pan. A stopped car never auto-recenters: the pan was
 * intentional and nothing is moving away.
 */
internal object IduCarMapFollowPolicy {

    /** Idle time before the map returns to the car while moving. */
    const val AUTO_RECENTER_IDLE_MS = 20_000L

    fun reset(): IduCarMapFollowState = IduCarMapFollowState()

    fun onUserInteraction(
        state: IduCarMapFollowState,
        nowElapsedMs: Long,
    ): IduCarMapFollowState = state.copy(
        following = false,
        lastInteractionElapsedMs = nowElapsedMs,
    )

    fun recenter(state: IduCarMapFollowState): IduCarMapFollowState = state.copy(
        following = true,
        lastInteractionElapsedMs = null,
    )

    /**
     * True when the owner panned the focused map, the car is moving and
     * [AUTO_RECENTER_IDLE_MS] have passed without a new gesture. A backwards
     * clock is ignored instead of pinning the map forever.
     */
    fun shouldAutoRecenter(
        state: IduCarMapFollowState,
        nowElapsedMs: Long,
        moving: Boolean,
    ): Boolean {
        if (state.following || !moving) return false
        val last = state.lastInteractionElapsedMs ?: return false
        val elapsed = nowElapsedMs - last
        if (elapsed < 0L) return false
        return elapsed >= AUTO_RECENTER_IDLE_MS
    }

    fun step(
        state: IduCarMapFollowState,
        nowElapsedMs: Long,
        moving: Boolean,
    ): IduCarMapFollowDecision = if (shouldAutoRecenter(state, nowElapsedMs, moving)) {
        IduCarMapFollowDecision(state = recenter(state), recenter = true)
    } else {
        IduCarMapFollowDecision(state = state, recenter = false)
    }
}
