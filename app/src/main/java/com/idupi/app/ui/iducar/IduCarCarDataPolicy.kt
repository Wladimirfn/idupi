package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import java.util.Locale
import kotlin.math.roundToInt

/** One small car-data row shown next to the big speed. */
internal data class IduCarCarDataRow(
    val label: String,
    val value: String,
)

/**
 * R9g car data for the bottom speed pile, already formatted for the small
 * right-hand rows. The focus chip only needs [odometerText]; [rows] adds the
 * trip and the next service whenever the app knows them.
 */
internal data class IduCarCarData(
    val odometerText: String? = null,
    val tripText: String? = null,
    val nextServiceText: String? = null,
) {
    fun rows(): List<IduCarCarDataRow> = buildList {
        odometerText?.let {
            add(IduCarCarDataRow(IduCarCarDataPolicy.LABEL_ODOMETER, it))
        }
        tripText?.let {
            add(IduCarCarDataRow(IduCarCarDataPolicy.LABEL_TRIP, it))
        }
        nextServiceText?.let {
            add(IduCarCarDataRow(IduCarCarDataPolicy.LABEL_SERVICE, it))
        }
    }
}

/**
 * R9g pure formatting and omission rules for the car data pile. Every row uses
 * data the app already has: the vehicle odometer, the R9g trip accumulator and
 * the existing maintenance policy. A missing value omits its row instead of
 * showing a placeholder.
 */
internal object IduCarCarDataPolicy {

    const val LABEL_ODOMETER = "Odómetro"
    const val LABEL_TRIP = "Viaje"
    const val LABEL_SERVICE = "Próx. servicio"

    fun build(
        odometerKm: Int?,
        tripDistanceMeters: Double?,
        tripDurationMillis: Long?,
        nextServiceText: String?,
    ): IduCarCarData = IduCarCarData(
        odometerText = odometerText(odometerKm),
        tripText = tripText(tripDistanceMeters, tripDurationMillis),
        nextServiceText = nextServiceText?.takeIf { it.isNotBlank() },
    )

    fun odometerText(odometerKm: Int?): String? {
        val km = odometerKm?.takeIf { it >= 0 } ?: return null
        return "${VehicleMaintenancePolicy.formatKm(km)} km"
    }

    /** "850 m" below a kilometre, "12,3 km" above it. */
    fun distanceText(meters: Double?): String? {
        val value = meters?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        if (value < 1_000.0) return "${value.roundToInt()} m"
        val km = String.format(Locale.US, "%.1f", value / 1_000.0).replace('.', ',')
        return "$km km"
    }

    /** "24 min" under an hour, "1 h 05 min" above it. */
    fun durationText(millis: Long?): String? {
        val value = millis?.takeIf { it >= 0L } ?: return null
        val totalMinutes = value / 60_000L
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        return if (hours > 0L) {
            "$hours h ${minutes.toString().padStart(2, '0')} min"
        } else {
            "$minutes min"
        }
    }

    fun tripText(distanceMeters: Double?, durationMillis: Long?): String? {
        val parts = listOfNotNull(
            distanceText(distanceMeters),
            durationText(durationMillis),
        )
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }
}
