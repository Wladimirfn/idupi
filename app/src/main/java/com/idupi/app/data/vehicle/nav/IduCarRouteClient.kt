package com.idupi.app.data.vehicle.nav

import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * OSRM driving routes. The payload parser is a pure function so the shape is
 * pinned by JVM tests; the network call lives behind the same small client
 * pattern as the other IDUCar fetchers.
 */
internal object IduCarRouteClient {

    private const val ENDPOINT = "https://router.project-osrm.org/route/v1/driving"

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    fun requestUrl(from: IduCarRoutePoint, to: IduCarRoutePoint): String = buildString {
        append(ENDPOINT)
        append('/')
        append(formatCoordinate(from.longitude))
        append(',')
        append(formatCoordinate(from.latitude))
        append(';')
        append(formatCoordinate(to.longitude))
        append(',')
        append(formatCoordinate(to.latitude))
        append("?overview=full&geometries=geojson&steps=true")
    }

    suspend fun fetch(from: IduCarRoutePoint, to: IduCarRoutePoint): IduCarRoute? =
        withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(requestUrl(from, to))
                    .header("User-Agent", IduCarGeocoder.USER_AGENT)
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string() ?: return@use null
                    parse(body)
                }
            }.getOrNull()
        }

    /** Parses an OSRM `/route` payload into the route model, or null when unusable. */
    fun parse(raw: String): IduCarRoute? = runCatching {
        val root = Json.parseToJsonElement(raw).jsonObject
        val code = root["code"]?.jsonPrimitive?.content
        if (code != null && code != "Ok") return null
        val route = root["routes"]?.jsonArray?.firstOrNull()?.jsonObject ?: return null

        val distance = route["distance"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        val duration = route["duration"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        if (!distance.isFinite() || !duration.isFinite()) return null

        val points = route["geometry"]
            ?.jsonObject
            ?.get("coordinates")
            ?.jsonArray
            ?.mapNotNull(::parsePoint)
            .orEmpty()

        val steps = route["legs"]
            ?.jsonArray
            ?.flatMap { leg -> leg.jsonObject["steps"]?.jsonArray.orEmpty() }
            ?.mapNotNull { element -> parseStep(element.jsonObject) }
            .orEmpty()

        if (points.isEmpty() && steps.isEmpty()) return null
        IduCarRoute(
            points = points,
            distanceMeters = distance,
            durationSeconds = duration,
            steps = steps,
        )
    }.getOrNull()

    /** OSRM coordinates are `[longitude, latitude]`. */
    private fun parsePoint(element: kotlinx.serialization.json.JsonElement): IduCarRoutePoint? {
        val pair = element.jsonArray
        val longitude = pair.getOrNull(0)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        val latitude = pair.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return IduCarRoutePoint(latitude, longitude)
    }

    private fun parseStep(step: JsonObject): IduCarRouteStep? {
        val maneuver = step["maneuver"]?.jsonObject ?: return null
        val location = maneuver["location"]?.jsonArray ?: return null
        val longitude = location.getOrNull(0)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        val latitude = location.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return IduCarRouteStep(
            latitude = latitude,
            longitude = longitude,
            type = maneuver["type"]?.jsonPrimitive?.content.orEmpty(),
            modifier = maneuver["modifier"]?.jsonPrimitive?.contentOrNull(),
            exit = maneuver["exit"]?.jsonPrimitive?.content?.toIntOrNull(),
            name = step["name"]?.jsonPrimitive?.contentOrNull()?.takeIf { it.isNotBlank() },
            distanceMeters = step["distance"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: 0.0,
        )
    }

    private fun kotlinx.serialization.json.JsonPrimitive.contentOrNull(): String? =
        content.takeIf { this !is kotlinx.serialization.json.JsonNull }

    /** Locale-independent: a comma would break the OSRM path. */
    fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.6f", value)
}
