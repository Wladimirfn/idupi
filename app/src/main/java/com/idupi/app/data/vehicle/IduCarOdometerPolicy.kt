package com.idupi.app.data.vehicle

import kotlin.math.floor

/**
 * R10b pure decision for adding a drive's distance to the vehicle odometer.
 *
 * The cockpit calls it twice per drive:
 *
 * - on checkpoints, every time the accumulated distance crosses a whole
 *   kilometre, so a crash or a killed projection loses less than 1 km;
 * - once when the projection ends, which adds the last whole kilometre and
 *   records the trip summary.
 *
 * The session keeps the cumulative distance of its last persisted checkpoint,
 * so the next decision only adds the new delta and a repeated call never
 * counts the same metres twice. The sub-kilometre remainder survives across
 * drives, so 0.6 km today and 0.5 km tomorrow become one whole kilometre.
 * Trips below [MIN_TRIP_KM] are ignored.
 */
internal object IduCarOdometerPolicy {

    /** A shorter drive is noise (moving the car in a parking lot). */
    const val MIN_TRIP_KM = 0.1

    /**
     * One decision: whole kilometres to add, the remainder to carry into the
     * next decision, the cumulative distance that becomes the next checkpoint
     * and whether the trip is long enough to count at all.
     */
    data class Step(
        val addKm: Int,
        val remainderKm: Double,
        val nextCumulativeKm: Double,
        val counted: Boolean,
    )

    fun step(
        cumulativeKm: Double,
        lastCumulativeKm: Double,
        remainderKm: Double,
    ): Step {
        val cumulative = saneKm(cumulativeKm)
        val lastCumulative = saneKm(lastCumulativeKm)
        val remainder = saneRemainder(remainderKm)
        if (cumulative < MIN_TRIP_KM) {
            return Step(
                addKm = 0,
                remainderKm = remainder,
                nextCumulativeKm = cumulative,
                counted = false,
            )
        }
        val delta = (cumulative - lastCumulative).coerceAtLeast(0.0)
        val total = remainder + delta
        val whole = floor(total).toInt().coerceAtLeast(0)
        return Step(
            addKm = whole,
            remainderKm = (total - whole).coerceIn(0.0, 0.999_999),
            nextCumulativeKm = cumulative,
            counted = true,
        )
    }

    /**
     * Persists the checkpoint when at least one whole kilometre was crossed;
     * below that the state is returned untouched, so the caller writes nothing
     * to disk on every GPS fix.
     */
    fun checkpoint(
        state: VehicleGarageState,
        vehicleId: String?,
        sessionId: String,
        cumulativeKm: Double,
    ): VehicleGarageState {
        val vehicle = state.vehicles.firstOrNull { it.id == vehicleId } ?: return state
        if (sessionId.isBlank()) return state
        if (state.lastTrip?.sessionId == sessionId) return state
        val progress = state.driveSession
            ?.takeIf { it.sessionId == sessionId && it.vehicleId == vehicle.id }
            ?: DriveSessionProgress(sessionId = sessionId, vehicleId = vehicle.id)
        val step = step(
            cumulativeKm = cumulativeKm,
            lastCumulativeKm = progress.lastCumulativeKm,
            remainderKm = state.odometerRemainderKm,
        )
        if (!step.counted || step.addKm <= 0) return state
        val vehicles = state.vehicles.map {
            if (it.id == vehicle.id) {
                it.copy(odometerKm = (it.odometerKm + step.addKm).coerceAtLeast(0))
            } else {
                it
            }
        }
        return state.copy(
            vehicles = vehicles,
            driveSession = progress.copy(lastCumulativeKm = step.nextCumulativeKm),
            odometerRemainderKm = step.remainderKm,
        )
    }

    /**
     * Ends the session: adds the last whole kilometre, keeps the remainder for
     * the next drive and records [DriveTripSummary] (km, duration, end time).
     * Repeating the call with the same session id is a no-op.
     */
    fun settle(
        state: VehicleGarageState,
        vehicleId: String?,
        sessionId: String,
        cumulativeKm: Double,
        durationMillis: Long,
        endedAtMillis: Long,
    ): VehicleGarageState {
        val vehicle = state.vehicles.firstOrNull { it.id == vehicleId } ?: return state
        if (sessionId.isBlank()) return state
        if (state.lastTrip?.sessionId == sessionId) return state
        val progress = state.driveSession
            ?.takeIf { it.sessionId == sessionId && it.vehicleId == vehicle.id }
        val step = step(
            cumulativeKm = cumulativeKm,
            lastCumulativeKm = progress?.lastCumulativeKm ?: 0.0,
            remainderKm = state.odometerRemainderKm,
        )
        if (!step.counted) {
            // An ignored trip still closes its session, but records nothing.
            return if (progress != null) state.copy(driveSession = null) else state
        }
        val vehicles = if (step.addKm > 0) {
            state.vehicles.map {
                if (it.id == vehicle.id) {
                    it.copy(odometerKm = (it.odometerKm + step.addKm).coerceAtLeast(0))
                } else {
                    it
                }
            }
        } else {
            state.vehicles
        }
        return state.copy(
            vehicles = vehicles,
            driveSession = null,
            odometerRemainderKm = step.remainderKm,
            lastTrip = DriveTripSummary(
                sessionId = sessionId,
                vehicleId = vehicle.id,
                distanceKm = step.nextCumulativeKm,
                durationMillis = durationMillis.coerceAtLeast(0L),
                endedAtMillis = endedAtMillis.coerceAtLeast(0L),
            ),
        )
    }

    private fun saneKm(value: Double): Double =
        value.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0

    /** The carry is always below one kilometre; clamp malformed stored data. */
    private fun saneRemainder(value: Double): Double =
        value.takeIf { it.isFinite() && it >= 0.0 }?.coerceAtMost(1.0) ?: 0.0
}
