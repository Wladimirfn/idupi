package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarManeuver
import com.idupi.app.data.vehicle.nav.IduCarNavSource
import kotlin.math.roundToInt

/**
 * UI text for the rally arrow. Pure so it can be unit-tested, and neutral
 * Spanish ("tú", no voseo) for every string the driver reads.
 */
internal object IduCarNavTextFormatter {

    /**
     * "350 m" below one kilometre, "1,2 km" from 1,000 m up, with the Spanish
     * decimal comma. Values are rounded to the nearest 100 m.
     */
    fun distanceText(meters: Int?): String? {
        val value = meters ?: return null
        if (value < 1_000) return "$value m"
        val tenths = (value / 100.0).roundToInt()
        val whole = tenths / 10
        val fraction = tenths % 10
        return if (fraction == 0) "$whole km" else "$whole,$fraction km"
    }

    fun sourceCaption(source: IduCarNavSource): String = when (source) {
        IduCarNavSource.WAZE -> "Waze"
        IduCarNavSource.GOOGLE_MAPS -> "Google Maps"
        IduCarNavSource.IDUCAR_ROUTE -> "Ruta IDUCar"
    }

    fun maneuverCaption(
        maneuver: IduCarManeuver,
        roundaboutExit: Int? = null,
    ): String = when (maneuver) {
        IduCarManeuver.STRAIGHT -> "Continúa recto"
        IduCarManeuver.SLIGHT_LEFT -> "Gira ligeramente a la izquierda"
        IduCarManeuver.LEFT -> "Gira a la izquierda"
        IduCarManeuver.SHARP_LEFT -> "Gira pronunciadamente a la izquierda"
        IduCarManeuver.SLIGHT_RIGHT -> "Gira ligeramente a la derecha"
        IduCarManeuver.RIGHT -> "Gira a la derecha"
        IduCarManeuver.SHARP_RIGHT -> "Gira pronunciadamente a la derecha"
        IduCarManeuver.U_TURN -> "Da la vuelta"
        IduCarManeuver.ROUNDABOUT -> if (roundaboutExit != null) {
            "Rotonda, salida $roundaboutExit"
        } else {
            "Rotonda"
        }
        IduCarManeuver.MERGE -> "Incorpórate"
        IduCarManeuver.FORK_LEFT -> "Bifurcación a la izquierda"
        IduCarManeuver.FORK_RIGHT -> "Bifurcación a la derecha"
        IduCarManeuver.ARRIVE -> "Llegada"
        IduCarManeuver.UNKNOWN -> "Sigue la ruta"
    }
}
