package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.VideoConsent

/** Whether the car surface may show the video surface right now. */
internal enum class VideoAccess {
    SHOW_VIDEO,
    AUDIO_ONLY,
}

/**
 * Pure safety gate for the in-car web video surface.
 *
 * Parked: video is free.
 * Moving: audio only unless the owner signed a consent for the current trip.
 * Unknown: treat as moving when the car reports that video is forbidden;
 * otherwise video is allowed.
 */
internal object VideoAccessPolicy {

    fun evaluate(
        drivingState: IduCarDrivingState,
        carForbidsVideo: Boolean?,
        activeConsent: VideoConsent?,
        currentTripId: String?,
    ): VideoAccess {
        val consentForTrip = activeConsent?.takeIf {
            currentTripId != null && it.tripId == currentTripId
        }
        return when (drivingState) {
            IduCarDrivingState.Parked -> VideoAccess.SHOW_VIDEO
            is IduCarDrivingState.Moving ->
                if (consentForTrip != null) VideoAccess.SHOW_VIDEO else VideoAccess.AUDIO_ONLY
            IduCarDrivingState.Unknown -> when {
                carForbidsVideo != true -> VideoAccess.SHOW_VIDEO
                consentForTrip != null -> VideoAccess.SHOW_VIDEO
                else -> VideoAccess.AUDIO_ONLY
            }
        }
    }
}

/** Current trip: the id opened by a moving transition and when parking started. */
internal data class TripLifecycleState(
    val tripId: String? = null,
    val parkedSinceMillis: Long? = null,
)

internal data class TripLifecycleDecision(
    val next: TripLifecycleState,
    val startedTrip: Boolean = false,
    val endedTrip: Boolean = false,
)

/**
 * Pure trip lifecycle. A trip starts on the first Moving state; it ends after
 * 10 continuous minutes Parked (or explicitly at session end). Unknown breaks
 * the continuous-park streak but does not start or end a trip by itself.
 */
internal object TripLifecyclePolicy {

    const val PARKED_END_WINDOW_MILLIS = 10 * 60 * 1000L

    fun reduce(
        current: TripLifecycleState,
        drivingState: IduCarDrivingState,
        nowMillis: Long,
        newTripId: String,
    ): TripLifecycleDecision = when (drivingState) {
        is IduCarDrivingState.Moving -> {
            if (current.tripId == null) {
                TripLifecycleDecision(
                    next = TripLifecycleState(tripId = newTripId),
                    startedTrip = true,
                )
            } else {
                TripLifecycleDecision(TripLifecycleState(tripId = current.tripId))
            }
        }

        IduCarDrivingState.Parked -> {
            if (current.tripId == null) {
                TripLifecycleDecision(current)
            } else {
                val parkedSince = current.parkedSinceMillis ?: nowMillis
                if (nowMillis - parkedSince >= PARKED_END_WINDOW_MILLIS) {
                    TripLifecycleDecision(next = TripLifecycleState(), endedTrip = true)
                } else {
                    TripLifecycleDecision(
                        TripLifecycleState(
                            tripId = current.tripId,
                            parkedSinceMillis = parkedSince,
                        ),
                    )
                }
            }
        }

        IduCarDrivingState.Unknown ->
            TripLifecycleDecision(TripLifecycleState(tripId = current.tripId))
    }

    fun endSession(current: TripLifecycleState): TripLifecycleDecision =
        TripLifecycleDecision(
            next = TripLifecycleState(),
            endedTrip = current.tripId != null,
        )
}
