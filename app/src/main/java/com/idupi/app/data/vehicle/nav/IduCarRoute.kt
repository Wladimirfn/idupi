package com.idupi.app.data.vehicle.nav

/** One WGS84 point of a route, as decimal degrees. */
data class IduCarRoutePoint(
    val latitude: Double,
    val longitude: Double,
)

/**
 * One OSRM step: where its maneuver happens, what kind it is, and the road
 * name the driver would read.
 */
data class IduCarRouteStep(
    val latitude: Double,
    val longitude: Double,
    val type: String,
    val modifier: String?,
    val exit: Int?,
    val name: String?,
    val distanceMeters: Double,
)

/** A driving route returned by OSRM, with its full geometry and steps. */
data class IduCarRoute(
    val points: List<IduCarRoutePoint>,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val steps: List<IduCarRouteStep>,
)
