package com.idupi.app.data.lan.androidtv

/**
 * Pure absolute-volume plan for Android TV (home-control live fix).
 *
 * The protocol has no "set volume" command: the driver presses VOLUME_UP/DOWN,
 * re-reads the TV state after each press and uses the press count as a fallback
 * when no frame arrives. This object keeps the delta, clamp, stop and fallback
 * rules testable without a TV.
 */
object VolumeSetPlan {

    const val MAX_PRESSES = 60

    fun target(current: Int, requested: Int, max: Int): Int {
        val limit = max.coerceAtLeast(0)
        return requested.coerceIn(0, limit)
    }

    fun direction(current: Int, target: Int): Int = if (current < target) 1 else -1

    fun nextLevel(current: Int, direction: Int, max: Int): Int =
        (current + direction).coerceIn(0, max.coerceAtLeast(0))

    /**
     * Presses until [target] is reached or [MAX_PRESSES] is spent. [read]
     * returns the level reported by a fresh state frame, or null when none
     * arrived inside the driver's 400 ms window (then the press count applies).
     */
    suspend fun run(
        start: Int,
        target: Int,
        max: Int,
        read: suspend () -> Int?,
        press: suspend (Int) -> Unit,
    ): Int {
        var current = start
        var presses = 0
        while (current != target && presses < MAX_PRESSES) {
            val direction = direction(current, target)
            press(direction)
            presses++
            val reported = read()
            current = reported ?: nextLevel(current, direction, max)
        }
        return current
    }
}
