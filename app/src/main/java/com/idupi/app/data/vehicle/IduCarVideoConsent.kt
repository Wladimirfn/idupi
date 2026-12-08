package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/** Who the owner declares will watch the video while the car is moving. */
@Serializable
enum class VideoConsentPurpose(val label: String) {
    PASSENGER_FRONT("Pasajero adelante"),
    PASSENGER_BACK("Pasajeros atrás"),
}

/**
 * One signed, trip-scoped video consent. Entries are append-only in the local
 * log and are never uploaded anywhere.
 */
@Serializable
data class VideoConsent(
    val id: String,
    val signedAtMillis: Long,
    val tripId: String,
    val declaredPurpose: VideoConsentPurpose,
    val signerLabel: String,
    val vehicleId: String = "",
    val vehicleLabel: String = "",
    val appHost: String = "",
)
