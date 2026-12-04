package com.idupi.app.data.vehicle.nav

import java.util.Locale

/**
 * Maps OSRM maneuver fields to the shapes the rally arrow can draw. Pure and
 * locale-free so it runs in JVM tests; the roundabout exit stays a separate
 * field on [IduCarNextTurn].
 */
internal object IduCarManeuverMapping {

    @Suppress("UNUSED_PARAMETER")
    fun map(type: String?, modifier: String?, exit: Int?): IduCarManeuver {
        val kind = type?.trim()?.lowercase(Locale.US).orEmpty()
        val direction = modifier?.trim()?.lowercase(Locale.US).orEmpty()
        return when (kind) {
            "arrive" -> IduCarManeuver.ARRIVE
            "roundabout", "rotary", "roundabout turn" -> IduCarManeuver.ROUNDABOUT
            "merge" -> IduCarManeuver.MERGE
            "fork" -> when (direction) {
                "left", "slight left", "sharp left" -> IduCarManeuver.FORK_LEFT
                "right", "slight right", "sharp right" -> IduCarManeuver.FORK_RIGHT
                else -> IduCarManeuver.UNKNOWN
            }
            "turn", "end of road", "continue", "new name", "use lane",
            "on ramp", "off ramp", "ramp" -> byDirection(direction)
            else -> IduCarManeuver.UNKNOWN
        }
    }

    fun map(step: IduCarRouteStep): IduCarManeuver =
        map(step.type, step.modifier, step.exit)

    private fun byDirection(direction: String): IduCarManeuver = when (direction) {
        "left" -> IduCarManeuver.LEFT
        "slight left" -> IduCarManeuver.SLIGHT_LEFT
        "sharp left" -> IduCarManeuver.SHARP_LEFT
        "right" -> IduCarManeuver.RIGHT
        "slight right" -> IduCarManeuver.SLIGHT_RIGHT
        "sharp right" -> IduCarManeuver.SHARP_RIGHT
        "uturn", "u-turn" -> IduCarManeuver.U_TURN
        "straight", "" -> IduCarManeuver.STRAIGHT
        else -> IduCarManeuver.UNKNOWN
    }
}
