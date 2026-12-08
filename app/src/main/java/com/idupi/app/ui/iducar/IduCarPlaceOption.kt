package com.idupi.app.ui.iducar

/**
 * R9a/R9b: one destination candidate the cockpit can offer after a navigation
 * search. The host fills the list best first and the cockpit (R9b) slides the
 * options out from the map; tapping one reroutes through
 * [IduCarCockpitHost.choosePlaceOption].
 *
 * [detail] is a short address or city line, and [distanceText] is the straight
 * line distance from the car ("1,2 km", "350 m"), or null when the position was
 * unknown.
 */
data class IduCarPlaceOption(
    val label: String,
    val detail: String,
    val distanceText: String?,
)
