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
 *
 * R10a: the pile is read while driving, so [style] holds the type sizes and how
 * many rows fit at each screen size. The wide cockpit keeps all three rows; the
 * compact one drops the lowest-priority row (next service) instead of shrinking
 * the text back to the old unreadable sizes. The focus chip keeps the odometer
 * and the trip.
 */
internal object IduCarCarDataPolicy {

    const val LABEL_ODOMETER = "Odómetro"
    const val LABEL_TRIP = "Viaje"
    const val LABEL_SERVICE = "Próx. servicio"

    /**
     * One layout choice for the pile. Sizes are in sp because they feed Compose
     * `Text` directly; the pure tests pin the readability floor.
     */
    data class IduCarCarDataStyle(
        val labelSp: Float,
        val valueSp: Float,
        val speedSp: Float,
        val unitSp: Float,
        val rowSpacingDp: Int,
        val horizontalPaddingDp: Int,
        val maxRows: Int,
    )

    /**
     * R10a sizes. The old pile used 7/8 sp on the compact screen and 9/9 sp on
     * the wide one; these are visibly larger and still fit the 64 dp pile.
     */
    fun style(compact: Boolean, focus: Boolean = false): IduCarCarDataStyle = when {
        focus -> IduCarCarDataStyle(
            labelSp = 9f,
            valueSp = 10f,
            speedSp = 24f,
            unitSp = 8f,
            rowSpacingDp = 1,
            horizontalPaddingDp = 8,
            maxRows = 2,
        )
        compact -> IduCarCarDataStyle(
            labelSp = 10f,
            valueSp = 11f,
            speedSp = 32f,
            unitSp = 9f,
            rowSpacingDp = 1,
            horizontalPaddingDp = 6,
            maxRows = 2,
        )
        else -> IduCarCarDataStyle(
            labelSp = 11f,
            valueSp = 12f,
            speedSp = 38f,
            unitSp = 9f,
            rowSpacingDp = 2,
            horizontalPaddingDp = 10,
            maxRows = 3,
        )
    }

    /** Rows arrive in priority order (odometer, trip, service). */
    fun visibleRows(rows: List<IduCarCarDataRow>, maxRows: Int): List<IduCarCarDataRow> =
        rows.take(maxRows.coerceAtLeast(0))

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
