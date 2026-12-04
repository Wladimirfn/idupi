package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarGeocodedPlace
import com.idupi.app.data.vehicle.nav.IduCarRouteGeometry
import com.idupi.app.data.vehicle.nav.IduCarRoutePoint
import java.util.Locale
import kotlin.math.roundToInt

/**
 * R9a: distance and text helpers for the destination candidates. Pure so the
 * JVM tests pin the formats without an Activity.
 */
internal object IduCarPlaceDistance {

    /** Short, drivable copy: metres under 1 km, one decimal of km above it. */
    fun format(meters: Double?): String? {
        if (meters == null || meters.isNaN() || meters < 0.0) return null
        if (meters < 1_000.0) return "${meters.roundToInt()} m"
        val kilometres = String.format(Locale.US, "%.1f", meters / 1_000.0)
        return kilometres.replace('.', ',') + " km"
    }

    /** Straight line from [origin] to [place], or null when either is unknown. */
    fun distanceText(origin: IduCarRoutePoint?, place: IduCarGeocodedPlace): String? {
        if (origin == null) return null
        return format(
            IduCarRouteGeometry.distanceMeters(
                fromLatitude = origin.latitude,
                fromLongitude = origin.longitude,
                toLatitude = place.latitude,
                toLongitude = place.longitude,
            ),
        )
    }
}

/**
 * R9a: the candidate list the cockpit shows after a successful navigation
 * search. The resolved place comes first, then the other results of the same
 * source, at most [limit] options, duplicates removed.
 */
internal object IduCarPlaceOptionsPolicy {

    fun build(
        chosen: IduCarGeocodedPlace?,
        candidates: List<IduCarGeocodedPlace>,
        origin: IduCarRoutePoint?,
        limit: Int = 3,
    ): List<IduCarPlaceOption> = ordered(chosen, candidates, limit).map { option(it, origin) }

    /** The same order as [build], kept as places so a tap can reroute to it. */
    fun ordered(
        chosen: IduCarGeocodedPlace?,
        candidates: List<IduCarGeocodedPlace>,
        limit: Int = 3,
    ): List<IduCarGeocodedPlace> {
        if (limit <= 0) return emptyList()
        val ordered = buildList {
            chosen?.let { add(it) }
            candidates.forEach { candidate ->
                if (none { samePlace(it, candidate) }) add(candidate)
            }
        }
        return ordered.take(limit)
    }

    fun option(place: IduCarGeocodedPlace, origin: IduCarRoutePoint?): IduCarPlaceOption =
        IduCarPlaceOption(
            label = place.label,
            detail = detail(place),
            distanceText = IduCarPlaceDistance.distanceText(origin, place),
        )

    /** A short address line; never repeats the label alone. */
    fun detail(place: IduCarGeocodedPlace): String {
        val parts = listOfNotNull(
            place.street?.takeIf { it.isNotBlank() && !it.equals(place.label, ignoreCase = true) },
            place.city?.takeIf { it.isNotBlank() },
        ).distinct()
        if (parts.isNotEmpty()) return parts.joinToString(", ")
        return place.houseNumber.orEmpty()
    }

    private fun samePlace(a: IduCarGeocodedPlace, b: IduCarGeocodedPlace): Boolean =
        a.label.equals(b.label, ignoreCase = true) &&
            kotlin.math.abs(a.latitude - b.latitude) < 0.000001 &&
            kotlin.math.abs(a.longitude - b.longitude) < 0.000001
}
