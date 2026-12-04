package com.idupi.app.data.vehicle.nav

import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/** A place resolved by Nominatim, with the short label to read aloud. */
data class IduCarGeocodedPlace(
    val latitude: Double,
    val longitude: Double,
    val label: String,
) {
    fun toPoint(): IduCarRoutePoint = IduCarRoutePoint(latitude, longitude)
}

/**
 * Nominatim search for "llévame a X". Requests carry only the app's own
 * User-Agent: no email, no account, no personal data. The parser is pure so the
 * payload shape is covered by JVM tests.
 */
internal object IduCarGeocoder {

    const val USER_AGENT = "IDUPI-IDUCar/1.0"

    private const val ENDPOINT = "https://nominatim.openstreetmap.org/search"
    private const val VIEWBOX_DEGREES = 0.5

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Chile-wide search biased around [near] when a position is known. The
     * viewbox is a hint only (`bounded=0`), so a place outside it still wins.
     */
    fun requestUrl(query: String, near: IduCarRoutePoint?): String = buildString {
        append(ENDPOINT)
        append("?format=jsonv2&limit=1&countrycodes=cl&q=")
        append(encode(query))
        if (near != null) {
            append("&viewbox=")
            append(formatCoordinate(near.longitude - VIEWBOX_DEGREES))
            append(',')
            append(formatCoordinate(near.latitude + VIEWBOX_DEGREES))
            append(',')
            append(formatCoordinate(near.longitude + VIEWBOX_DEGREES))
            append(',')
            append(formatCoordinate(near.latitude - VIEWBOX_DEGREES))
            append("&bounded=0")
        }
    }

    suspend fun search(query: String, near: IduCarRoutePoint?): IduCarGeocodedPlace? {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                val request = Request.Builder()
                    .url(requestUrl(trimmed, near))
                    .header("User-Agent", USER_AGENT)
                    .build()
                http.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use null
                    val body = response.body?.string() ?: return@use null
                    parse(body)
                }
            }.getOrNull()
        }
    }

    /** Reads the first Nominatim result, or null when the answer is empty. */
    fun parse(raw: String): IduCarGeocodedPlace? = runCatching {
        val first = Json.parseToJsonElement(raw).jsonArray.firstOrNull()?.jsonObject ?: return null
        val latitude = first["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        val longitude = first["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return null
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        val displayName = first["display_name"]?.jsonPrimitive?.content.orEmpty()
        val name = first["name"]?.jsonPrimitive?.content.orEmpty()
        val label = name.trim().ifEmpty { displayName.substringBefore(',').trim() }
        if (label.isEmpty()) return null
        IduCarGeocodedPlace(latitude = latitude, longitude = longitude, label = label.take(80))
    }.getOrNull()

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.4f", value)
}
