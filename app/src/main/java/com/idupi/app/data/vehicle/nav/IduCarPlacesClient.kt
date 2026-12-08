package com.idupi.app.data.vehicle.nav

import android.content.Context
import android.util.Log
import com.idupi.app.data.connection.TokenCipher
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** R9a: what a Google Places lookup produced. */
internal sealed interface IduCarPlacesOutcome {
    /** No key is configured in Ajustes; the OSM chain is used as before. */
    data object NoKey : IduCarPlacesOutcome

    /** The monthly guard reached its cap; Places is not called again this month. */
    data object Capped : IduCarPlacesOutcome

    /** The key exists but the call failed or returned no places. */
    data object Empty : IduCarPlacesOutcome

    data class Found(val places: List<IduCarGeocodedPlace>) : IduCarPlacesOutcome
}

/** Seam so the geocoder can be exercised without the network. */
internal interface IduCarPlacesSource {
    suspend fun search(query: String, near: IduCarRoutePoint?): IduCarPlacesOutcome
}

/**
 * R9a: the owner's optional Google Places (New) key, encrypted with the same
 * Android Keystore AES-256-GCM helper the connection tokens use. The plain key
 * exists only while a request is being built: it is never logged, never shown
 * again and never written unencrypted.
 */
internal class IduCarPlacesKeyStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun hasKey(): Boolean = !read().isNullOrBlank()

    fun read(): String? = prefs.getString(KEY_ENCRYPTED, null)?.let(TokenCipher::decrypt)

    /** Blank input clears the key; returns false when encryption failed. */
    fun save(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.isEmpty()) return clear()
        val encrypted = TokenCipher.encrypt(clean) ?: return false
        prefs.edit().putString(KEY_ENCRYPTED, encrypted).apply()
        return true
    }

    fun clear(): Boolean {
        prefs.edit().remove(KEY_ENCRYPTED).apply()
        return true
    }

    private companion object {
        const val PREFS_NAME = "iducar_places"
        const val KEY_ENCRYPTED = "places_api_key_encrypted"
    }
}

/**
 * R9a: Text Search Pro has a 5,000 calls/month free cap. The guard stops at
 * 4,500 so a busy month can never cross it, and the counter is local and per
 * calendar month.
 */
internal object IduCarPlacesQuotaPolicy {

    const val MONTHLY_LIMIT = 4_500

    /** "2026-12" for the given instant in [zone]. */
    fun monthKey(nowMillis: Long, zone: ZoneId = ZoneId.systemDefault()): String =
        YearMonth.from(java.time.Instant.ofEpochMilli(nowMillis).atZone(zone)).toString()

    fun allows(storedMonth: String?, used: Int, currentMonth: String): Boolean =
        storedMonth != currentMonth || used < MONTHLY_LIMIT
}

/** Local, per-month call counter for the Places cap. Not secret. */
internal class IduCarPlacesQuotaStore(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun canCall(nowMillis: Long = System.currentTimeMillis()): Boolean =
        IduCarPlacesQuotaPolicy.allows(
            storedMonth = prefs.getString(KEY_MONTH, null),
            used = prefs.getInt(KEY_COUNT, 0),
            currentMonth = IduCarPlacesQuotaPolicy.monthKey(nowMillis),
        )

    /**
     * Counts the attempt before the call: a request that fails late is cheaper
     * than a counter that can drift below the real usage.
     */
    fun recordCall(nowMillis: Long = System.currentTimeMillis()) {
        val month = IduCarPlacesQuotaPolicy.monthKey(nowMillis)
        val storedMonth = prefs.getString(KEY_MONTH, null)
        val used = if (storedMonth == month) prefs.getInt(KEY_COUNT, 0) else 0
        prefs.edit()
            .putString(KEY_MONTH, month)
            .putInt(KEY_COUNT, used + 1)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "iducar_places"
        const val KEY_MONTH = "quota_month"
        const val KEY_COUNT = "quota_count"
    }
}

/** R9a: the exact Text Search (New) request. Pure, so the body is testable. */
internal object IduCarPlacesRequest {

    const val URL = "https://places.googleapis.com/v1/places:searchText"
    const val FIELD_MASK = "places.displayName,places.formattedAddress,places.location"
    const val LANGUAGE_CODE = "es"
    const val REGION_CODE = "CL"
    const val PAGE_SIZE = 5
    const val BIAS_RADIUS_METERS = 30_000.0
    const val API_KEY_HEADER = "X-Goog-Api-Key"
    const val FIELD_MASK_HEADER = "X-Goog-FieldMask"

    fun body(query: String, near: IduCarRoutePoint?): String = buildJsonObject {
        put("textQuery", query)
        put("languageCode", LANGUAGE_CODE)
        put("regionCode", REGION_CODE)
        put("pageSize", PAGE_SIZE)
        if (near != null) {
            putJsonObject("locationBias") {
                putJsonObject("circle") {
                    putJsonObject("center") {
                        put("latitude", near.latitude)
                        put("longitude", near.longitude)
                    }
                    put("radius", BIAS_RADIUS_METERS)
                }
            }
        }
    }.toString()
}

/**
 * R9a: parses a Text Search response into the same place type the OSM chain
 * returns. The display name is the label; the city and the street line come
 * from the formatted address, which is "street, city, region, country" in
 * Chile.
 */
internal object IduCarPlacesParser {

    fun parse(body: String): List<IduCarGeocodedPlace> = runCatching {
        val root = Json.parseToJsonElement(body).jsonObject
        val places = root["places"]?.jsonArray ?: return@runCatching emptyList()
        places.mapNotNull { element ->
            val place = element.jsonObject
            val label = place.stringAt("displayName", "text")
                ?: return@mapNotNull null
            val location = place["location"]?.jsonObject ?: return@mapNotNull null
            val latitude = location.number("latitude") ?: return@mapNotNull null
            val longitude = location.number("longitude") ?: return@mapNotNull null
            val address = IduCarPlacesAddress.split(place["formattedAddress"]?.jsonPrimitive?.contentOrNull)
            IduCarGeocodedPlace(
                latitude = latitude,
                longitude = longitude,
                label = label.take(80),
                street = address.street,
                city = address.city,
            )
        }
    }.getOrDefault(emptyList())

    private fun JsonObject.stringAt(vararg path: String): String? {
        var current: kotlinx.serialization.json.JsonElement = this
        for (step in path) {
            current = current.jsonObject[step] ?: return null
        }
        return current.jsonPrimitive.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.number(key: String): Double? =
        get(key)?.jsonPrimitive?.contentOrNull?.toDoubleOrNull()
}

/** The two address halves the candidates show. */
internal data class IduCarPlacesAddressParts(val street: String?, val city: String?)

/** R9c: Google's status and reason from a non-2xx Text Search response. */
internal data class IduCarPlacesErrorInfo(val status: String?, val reason: String?)

/**
 * R9c: parses only the status and the first detail reason of Google's error
 * body (`{"error":{"code":400,"status":"INVALID_ARGUMENT","message":"…",
 * "details":[{"reason":"API_KEY_INVALID", …}]}}`).
 *
 * The message is deliberately ignored: it can echo request fields. The key
 * and the query never reach this parser.
 */
internal object IduCarPlacesErrorParser {

    fun parse(body: String?): IduCarPlacesErrorInfo {
        val error = runCatching {
            Json.parseToJsonElement(body.orEmpty()).jsonObject["error"]?.jsonObject
        }.getOrNull() ?: return IduCarPlacesErrorInfo(status = null, reason = null)
        val reason = (error["details"] as? JsonArray)
            ?.asSequence()
            ?.mapNotNull { (it as? JsonObject)?.token("reason") }
            ?.firstOrNull()
        return IduCarPlacesErrorInfo(
            status = error.token("status"),
            reason = reason,
        )
    }

    /** One line: `places: http 400 status=INVALID_ARGUMENT reason=API_KEY_INVALID`. */
    fun logLine(httpCode: Int, body: String?): String {
        val error = parse(body)
        return "places: http $httpCode " +
            "status=${error.status ?: "none"} reason=${error.reason ?: "none"}"
    }

    /**
     * Keeps one short token, so a hostile body can never inject a line break
     * or arbitrary text into logcat.
     */
    private fun JsonObject.token(key: String): String? =
        (get(key) as? JsonPrimitive)
            ?.contentOrNull
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.replace(NON_TOKEN_CHARS, "_")
            ?.take(64)

    private val NON_TOKEN_CHARS = Regex("[^A-Za-z0-9_-]")
}

internal object IduCarPlacesAddress {

    private val COUNTRY_NAMES = setOf("chile", "cl")

    /**
     * "Av. Costanera 123, Puerto Montt, Los Lagos, Chile" gives street
     * "Av. Costanera 123" and city "Puerto Montt"; "Puerto Montt, Los Lagos,
     * Chile" gives no street and city "Puerto Montt".
     */
    fun split(formattedAddress: String?): IduCarPlacesAddressParts {
        val parts = formattedAddress
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
            .toMutableList()
        if (parts.size > 1 && parts.last().lowercase() in COUNTRY_NAMES) {
            parts.removeAt(parts.lastIndex)
        }
        return when (parts.size) {
            0 -> IduCarPlacesAddressParts(street = null, city = null)
            1 -> IduCarPlacesAddressParts(street = null, city = parts[0])
            2 -> IduCarPlacesAddressParts(street = null, city = parts[0])
            else -> IduCarPlacesAddressParts(
                street = parts.first(),
                city = parts[parts.size - 2],
            )
        }
    }
}

/**
 * R9a: Google Places (New) Text Search as the first geocoding source when the
 * owner configured a key. Posts only the spoken query text, the language and
 * Chile as the region, biased 30 km around the car when the position is known.
 *
 * The key and the query never reach a log line.
 */
internal class IduCarPlacesClient(
    private val keyStore: IduCarPlacesKeyStore,
    private val quotaStore: IduCarPlacesQuotaStore,
    private val http: OkHttpClient = defaultPlacesHttp(),
) : IduCarPlacesSource {

    override suspend fun search(
        query: String,
        near: IduCarRoutePoint?,
    ): IduCarPlacesOutcome = withContext(Dispatchers.IO) {
        val key = keyStore.read()?.takeIf { it.isNotBlank() }
            ?: return@withContext IduCarPlacesOutcome.NoKey
        if (!quotaStore.canCall()) return@withContext IduCarPlacesOutcome.Capped
        quotaStore.recordCall()

        val request = Request.Builder()
            .url(IduCarPlacesRequest.URL)
            .header(IduCarPlacesRequest.API_KEY_HEADER, key)
            .header(IduCarPlacesRequest.FIELD_MASK_HEADER, IduCarPlacesRequest.FIELD_MASK)
            .post(
                IduCarPlacesRequest.body(query, near)
                    .toRequestBody(JSON_MEDIA_TYPE),
            )
            .build()

        val places = runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    // R9c: the HTTP code plus Google's status and reason only.
                    // Never the message (it can echo request fields), never the
                    // key, never the query.
                    val errorBody = runCatching { response.body?.string() }.getOrNull()
                    Log.i(LOG_TAG, IduCarPlacesErrorParser.logLine(response.code, errorBody))
                    return@use null
                }
                response.body?.string()?.let(IduCarPlacesParser::parse)
            }
        }.onFailure {
            Log.i(LOG_TAG, "places: ${it.javaClass.simpleName}")
        }.getOrNull()

        if (places.isNullOrEmpty()) {
            IduCarPlacesOutcome.Empty
        } else {
            IduCarPlacesOutcome.Found(places)
        }
    }

    private companion object {
        const val LOG_TAG = "IduCarVoice"
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}

private fun defaultPlacesHttp(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(8, TimeUnit.SECONDS)
    .readTimeout(8, TimeUnit.SECONDS)
    .callTimeout(10, TimeUnit.SECONDS)
    .build()
