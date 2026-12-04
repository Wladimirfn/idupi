package com.idupi.app.data.vehicle.nav

import android.util.Log
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
 * User-Agent: no email, no account, no personal data.
 *
 * R7e: cities first. The viewbox bias around the car used to win over a city
 * name ("Osorno" resolved to the volcano, "Temuco" to a street near Puerto
 * Montt). A settlement search without the viewbox now runs in parallel with
 * the biased search, and an exact settlement name wins. The parsers and the
 * selection rules are pure so the JVM tests cover them.
 */
internal object IduCarGeocoder {

    const val USER_AGENT = "IDUPI-IDUCar/1.0"

    private const val ENDPOINT = "https://nominatim.openstreetmap.org/search"
    private const val VIEWBOX_DEGREES = 0.5
    private const val SETTLEMENT_LIMIT = 3
    private const val BIASED_LIMIT = 5
    private const val LOG_TAG = "IduCarVoice"

    /** Longest first, so "la ciudad de Temuco" loses the whole filler. */
    private val LEADING_FILLERS = listOf(
        "a la ciudad de",
        "la ciudad de",
        "ciudad de",
        "a la",
        "al",
        "el",
        "la",
        "a",
    )

    private val LEADING_DECORATION = charArrayOf(
        ' ', '\t', '\n', '\r',
        '"', '\'', '«', '»', '“', '”', '‘', '’',
        '*', '¿', '¡',
    )

    private val TRAILING_DECORATION = charArrayOf(
        ' ', '\t', '\n', '\r',
        '.', ',', ';', ':', '!', '?', '¿', '¡',
        '"', '\'', '«', '»', '“', '”', '‘', '’', '*',
    )

    private val COMBINING_MARKS = Regex("\\p{M}+")

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Strips the articles and fillers a spoken destination carries ("la ciudad
     * de Osorno", "al mall", "a Temuco") and the trailing punctuation, keeping
     * the rest of the name untouched.
     */
    fun cleanQuery(raw: String): String {
        var current = raw.trim().trimStart(*LEADING_DECORATION)
        var changed = true
        while (changed && current.isNotEmpty()) {
            changed = false
            val lower = current.lowercase(Locale.ROOT)
            for (filler in LEADING_FILLERS) {
                if (lower == filler) {
                    current = ""
                    changed = true
                    break
                }
                if (lower.startsWith("$filler ")) {
                    current = current.substring(filler.length).trimStart(*LEADING_DECORATION)
                    changed = true
                    break
                }
            }
        }
        return current.trimEnd(*TRAILING_DECORATION).trim()
    }

    /**
     * Chile-wide search biased around [near] when a position is known. The
     * viewbox is a hint only (`bounded=0`), so a place outside it still wins.
     */
    fun requestUrl(
        query: String,
        near: IduCarRoutePoint?,
        limit: Int = 1,
    ): String = buildString {
        append(ENDPOINT)
        append("?format=jsonv2&limit=")
        append(limit)
        append("&countrycodes=cl&q=")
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

    /** Settlement-only search: no viewbox, so a city is not outranked by a landmark nearby. */
    fun settlementUrl(query: String): String = buildString {
        append(ENDPOINT)
        append("?format=jsonv2&limit=")
        append(SETTLEMENT_LIMIT)
        append("&countrycodes=cl&featureType=settlement&q=")
        append(encode(query))
    }

    suspend fun search(query: String, near: IduCarRoutePoint?): IduCarGeocodedPlace? {
        val cleaned = cleanQuery(query)
        if (cleaned.isEmpty()) return logOutcome("none", null)

        return withContext(Dispatchers.IO) {
            coroutineScope {
                // Nominatim etiquette: the common path is exactly these two
                // parallel requests. The unbounded retry only runs when the
                // biased search is empty.
                val settlementBatch = async { fetch(settlementUrl(cleaned)) }
                val biasedBatch = async { fetch(requestUrl(cleaned, near, limit = BIASED_LIMIT)) }
                val settlements = settlementBatch.await()
                val biased = biasedBatch.await()

                selectSettlement(settlements.places, cleaned)?.let { place ->
                    return@coroutineScope logOutcome("settlement", place)
                }
                selectBiased(biased.places, cleaned)?.let { place ->
                    return@coroutineScope logOutcome("biased", place)
                }

                var unboundedFailed = false
                if (near != null) {
                    val unbounded = fetch(requestUrl(cleaned, near = null, limit = BIASED_LIMIT))
                    unboundedFailed = unbounded.failed
                    selectBiased(unbounded.places, cleaned)?.let { place ->
                        return@coroutineScope logOutcome("unbounded", place)
                    }
                }

                settlements.places.firstOrNull()?.let { place ->
                    return@coroutineScope logOutcome("settlement", place)
                }

                val failed = settlements.failed || biased.failed || unboundedFailed
                logOutcome(if (failed) "http-error" else "none", null)
            }
        }
    }

    /** First result whose name equals the cleaned query, ignoring case and accents. */
    fun selectSettlement(
        results: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): IduCarGeocodedPlace? {
        val wanted = normalizeForCompare(cleanedQuery)
        if (wanted.isEmpty()) return null
        return results.firstOrNull { normalizeForCompare(it.label) == wanted }
    }

    /** First result whose name contains the query; otherwise the first result. */
    fun selectBiased(
        results: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): IduCarGeocodedPlace? {
        if (results.isEmpty()) return null
        val wanted = normalizeForCompare(cleanedQuery)
        if (wanted.isNotEmpty()) {
            results.firstOrNull { normalizeForCompare(it.label).contains(wanted) }?.let { return it }
        }
        return results.first()
    }

    /** Reads every Nominatim result that carries a usable point and name. */
    fun parseAll(raw: String): List<IduCarGeocodedPlace> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.mapNotNull { element ->
            val first = element.jsonObject
            val latitude = first["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
            val longitude = first["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
            if (!latitude.isFinite() || !longitude.isFinite()) return@mapNotNull null
            val displayName = first["display_name"]?.jsonPrimitive?.content.orEmpty()
            val name = first["name"]?.jsonPrimitive?.content.orEmpty()
            val label = name.trim().ifEmpty { displayName.substringBefore(',').trim() }
            if (label.isEmpty()) return@mapNotNull null
            IduCarGeocodedPlace(
                latitude = latitude,
                longitude = longitude,
                label = label.take(80),
            )
        }
    }.getOrDefault(emptyList())

    /** Reads the first Nominatim result, or null when the answer is empty. */
    fun parse(raw: String): IduCarGeocodedPlace? = parseAll(raw).firstOrNull()

    private data class GeocodeBatch(
        val places: List<IduCarGeocodedPlace>,
        val failed: Boolean,
    )

    private fun fetch(url: String): GeocodeBatch = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                GeocodeBatch(emptyList(), failed = true)
            } else {
                val body = response.body?.string()
                if (body == null) {
                    GeocodeBatch(emptyList(), failed = true)
                } else {
                    GeocodeBatch(parseAll(body), failed = false)
                }
            }
        }
    } catch (_: Throwable) {
        GeocodeBatch(emptyList(), failed = true)
    }

    /** Logs only the outcome kind: never the query or the resolved place. */
    private fun logOutcome(kind: String, place: IduCarGeocodedPlace?): IduCarGeocodedPlace? {
        Log.i(LOG_TAG, "geocode: $kind")
        return place
    }

    private fun normalizeForCompare(value: String): String =
        Normalizer.normalize(value.trim(), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
            .trim()

    private fun encode(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun formatCoordinate(value: Double): String = String.format(Locale.US, "%.4f", value)
}
