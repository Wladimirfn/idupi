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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * A place resolved by Nominatim or Photon, with the short label to read aloud.
 * The extra fields are Photon metadata used to match POIs, streets and
 * addresses; Nominatim results leave them null.
 */
data class IduCarGeocodedPlace(
    val latitude: Double,
    val longitude: Double,
    val label: String,
    val houseNumber: String? = null,
    val street: String? = null,
    val city: String? = null,
    val osmKey: String? = null,
    val osmValue: String? = null,
) {
    fun toPoint(): IduCarRoutePoint = IduCarRoutePoint(latitude, longitude)
}

/**
 * R9a: the resolved place, the other candidates of the same source (best
 * first, resolved place included) and the outcome kind that was logged.
 */
data class IduCarGeocodeResult(
    val place: IduCarGeocodedPlace?,
    val candidates: List<IduCarGeocodedPlace>,
    val kind: String,
)

/**
 * R9d: a house number found in an address query and the pieces around it.
 * [street] never includes the number; [city] is the trailing text after the
 * number ("presidente ibañez 2191 puerto montt") or after the spoken comma.
 */
internal data class IduCarHouseQuery(
    val number: String,
    val street: String,
    val city: String? = null,
)

/**
 * Nominatim search for "llévame a X". Requests carry only the app's own
 * User-Agent: no email, no account, no personal data.
 *
 * R7e: cities first. The viewbox bias around the car used to win over a city
 * name ("Osorno" resolved to the volcano, "Temuco" to a street near Puerto
 * Montt). A settlement search without the viewbox now runs in parallel with
 * the biased search, and an exact settlement name wins.
 *
 * R8b: a spoken name can lose a letter ("llévame a punta arena"). A result
 * that does not carry the query in its name is no longer accepted at once: it
 * becomes the last resort after a Photon lookup, which tolerates a small edit
 * distance. The parsers and the selection rules are pure so the JVM tests
 * cover them.
 *
 * R8c: a destination can be a mall, a street or an address, not only a city.
 * Photon now runs without `osm_tag`, so one call returns any feature, and a
 * feature is accepted when its name, street and city tokens cover at least
 * 60 % of the meaningful query tokens (or the R8b fuzzy rule holds). A query
 * with a house number prefers the matching address feature over the bare
 * street. The fused call also covers the misspelled-city case, so a miss
 * still costs one Photon request.
 *
 * R9d: a query with a house number ("presidente ibañez 2191") is an address,
 * not a street or a neighbourhood. It goes to one structured Nominatim
 * request (`street=<number> <street>`, `city`, `addressdetails=1`) plus one
 * Photon request, and only a house-level result is accepted. Without one the
 * search answers `address-miss` so the host hands the full original text to
 * the navigation app's own search, which resolves house numbers well.
 */
internal object IduCarGeocoder {

    private val CITY_CONNECTOR = Regex("""\s+en\s+""", RegexOption.IGNORE_CASE)

    const val USER_AGENT = "IDUPI-IDUCar/1.0"

    private const val ENDPOINT = "https://nominatim.openstreetmap.org/search"
    private const val PHOTON_ENDPOINT = "https://photon.komoot.io/api/"
    /** Chile only: west, south, east, north. The same query without it finds Venezuela. */
    private const val CHILE_BBOX = "-76,-56,-66,-17"
    private const val VIEWBOX_DEGREES = 0.5
    private const val SETTLEMENT_LIMIT = 3
    private const val BIASED_LIMIT = 5
    private const val PHOTON_LIMIT = 8
    private const val HOUSE_LIMIT = 5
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

    /** Words that carry no destination identity in a spoken query. */
    private val STOPWORDS = setOf(
        "a", "al", "de", "del", "el", "en", "la", "las", "los",
        "para", "por", "un", "una", "unas", "unos", "y",
    )

    private val TOKEN_SPLIT = Regex("[^a-z0-9]+")

    /** R9d: a house number is 1-5 digits, optionally with a letter ("2191 A"). */
    private val HOUSE_NUMBER = Regex("""\b\d{1,5}[a-z]?\b""", RegexOption.IGNORE_CASE)

    /** "número 2191", "numero 2191", "#2191" and "N° 2191" (also "Nº"). */
    private val HOUSE_MARKER = Regex(
        """(?:#|n\.?\s*[°º]\.?|n[uú]mero)\s*(\d{1,5}[a-z]?)\b""",
        RegexOption.IGNORE_CASE,
    )

    /** "11 de septiembre" and "18 de septiembre" are street names, not addresses. */
    private val DATE_CONNECTOR = Regex("""^\s*de\b""", RegexOption.IGNORE_CASE)

    /** Nominatim addresstype values that mean the result is the house itself. */
    private val HOUSE_LEVEL_TYPES = setOf("house", "building")

    /** OSM highway values that mean "this feature is a street". */
    private val STREET_OSM_VALUES = setOf(
        "motorway", "trunk", "primary", "secondary", "tertiary",
        "unclassified", "residential", "living_street", "pedestrian",
        "service", "track", "road", "street",
    )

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
        return joinCityConnector(current.trimEnd(*TRAILING_DECORATION).trim())
    }

    /**
     * "mall costanera en puerto montt" returns nothing from Nominatim, while
     * "mall costanera, puerto montt" finds the mall: the spoken "en" before
     * the city becomes a comma. Only the last connector is replaced, and never
     * at the start or the end of the query.
     */
    private fun joinCityConnector(query: String): String {
        val match = CITY_CONNECTOR.findAll(query).lastOrNull() ?: return query
        val before = query.substring(0, match.range.first).trimEnd(',', ' ')
        val after = query.substring(match.range.last + 1).trimStart()
        if (before.isEmpty() || after.isEmpty()) return query
        return "$before, $after"
    }

    /**
     * Search restricted to the viewbox around [near] when a position is known
     * (`bounded=1`): a generic place such as "terminal de buses" must resolve
     * to the local one, not to the best-ranked one in Valparaíso. Far places
     * still resolve through the settlement search, the unbounded retry
     * (`near == null`) and Photon.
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
            append("&bounded=1")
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

    /**
     * R8b/R8c: Photon tolerates a misspelling and also returns POIs, streets
     * and addresses, so it runs only when neither Nominatim source produced a
     * name match. No `osm_tag`: the fused call covers both the misspelled-city
     * case and the POI/address case, so a miss costs one Photon request. The
     * Chile bbox keeps the result in the country; [near] biases it around the
     * car when the position is known. It shares the client (and therefore the
     * timeouts) of Nominatim.
     */
    fun photonUrl(query: String, near: IduCarRoutePoint?): String = buildString {
        append(PHOTON_ENDPOINT)
        append("?q=")
        append(encode(query))
        append("&limit=")
        append(PHOTON_LIMIT)
        append("&bbox=")
        append(CHILE_BBOX)
        if (near != null) {
            append("&lat=")
            append(formatCoordinate(near.latitude))
            append("&lon=")
            append(formatCoordinate(near.longitude))
        }
    }

    /**
     * R9d: structured Nominatim search for a house address. Nominatim takes
     * `street=<house number> <street name>`, so the number is never mixed into
     * the free-text query. This is the one extra Nominatim request, and it
     * only runs when [detectHouseNumber] found a number.
     */
    fun houseUrl(house: IduCarHouseQuery): String = buildString {
        append(ENDPOINT)
        append("?format=jsonv2&limit=")
        append(HOUSE_LIMIT)
        append("&countrycodes=cl&addressdetails=1")
        append("&street=")
        append(encode("${house.number} ${house.street}"))
        house.city?.let { city ->
            append("&city=")
            append(encode(city))
        }
    }

    suspend fun search(query: String, near: IduCarRoutePoint?): IduCarGeocodedPlace? =
        searchDetailed(query, near, places = null).place

    /**
     * R9a: the whole navigation search as one value, so the host can offer the
     * other candidates of the source that answered without asking it again.
     * [places] is the optional Google Places source; a missing key, an empty
     * answer or a reached cap falls through to the unchanged OSM chain.
     */
    suspend fun searchDetailed(
        query: String,
        near: IduCarRoutePoint?,
        places: IduCarPlacesSource? = null,
    ): IduCarGeocodeResult {
        val cleaned = cleanQuery(query)
        if (cleaned.isEmpty()) {
            return result("empty-query", place = null, candidates = emptyList())
        }

        when (val outcome = places?.search(cleaned, near)) {
            is IduCarPlacesOutcome.Found -> {
                val winner = outcome.places.first()
                return result("google", winner, outcome.places)
            }

            // R9a: never pass the free cap. The OSM chain still answers.
            IduCarPlacesOutcome.Capped -> Log.i(LOG_TAG, "geocode: google-cap")
            IduCarPlacesOutcome.Empty,
            IduCarPlacesOutcome.NoKey,
            null -> Unit
        }

        return withContext(Dispatchers.IO) {
            coroutineScope {
                // R9d: an address with a house number never falls back to a
                // street centroid or a neighbourhood. One structured Nominatim
                // request plus one Photon request; only a house-level result is
                // accepted, else the caller searches the full text in the
                // navigation app.
                val house = detectHouseNumber(cleaned)
                if (house != null) {
                    val structuredBatch = async { fetch(houseUrl(house)) }
                    val photonBatch = async { fetch(photonUrl(cleaned, near), ::parsePhotonAll) }
                    val structured = structuredBatch.await()
                    selectHouseMatch(structured.places, house)?.let { place ->
                        return@coroutineScope result("address", place, listOf(place))
                    }
                    val photon = photonBatch.await()
                    selectPhotonHouse(photon.places, house)?.let { place ->
                        return@coroutineScope result(
                            "address",
                            place,
                            dedupeCandidates(place, photon.places),
                        )
                    }
                    // Shapes only, never the address text.
                    Log.i(
                        LOG_TAG,
                        "geocode miss: address s=${structured.shape()} p=${photon.shape()}",
                    )
                    return@coroutineScope result(
                        "address-miss",
                        place = null,
                        candidates = emptyList(),
                    )
                }

                // Nominatim etiquette: the common path is exactly these two
                // parallel requests. The unbounded retry only runs when the
                // biased search finds no name match, and Photon only runs on a
                // miss after that.
                val settlementBatch = async { fetch(settlementUrl(cleaned)) }
                val biasedBatch = async { fetch(requestUrl(cleaned, near, limit = BIASED_LIMIT)) }
                val settlements = settlementBatch.await()
                val biased = biasedBatch.await()

                chooseNameMatch(settlements.places, biased.places, emptyList(), cleaned)
                    ?.let {
                        return@coroutineScope result(
                            it.kind,
                            it.place,
                            candidatesFrom(it, settlements.places, biased.places, emptyList(), emptyList()),
                        )
                    }

                var unbounded = GeocodeBatch(emptyList(), failed = false)
                if (near != null) {
                    unbounded = fetch(requestUrl(cleaned, near = null, limit = BIASED_LIMIT))
                    chooseNameMatch(settlements.places, biased.places, unbounded.places, cleaned)
                        ?.let {
                            return@coroutineScope result(
                                it.kind,
                                it.place,
                                candidatesFrom(
                                    it,
                                    settlements.places,
                                    biased.places,
                                    unbounded.places,
                                    emptyList(),
                                ),
                            )
                        }
                }

                val photon = fetch(photonUrl(cleaned, near), ::parsePhotonAll)
                choosePlace(
                    settlements = settlements.places,
                    biased = biased.places,
                    unbounded = unbounded.places,
                    photon = photon.places,
                    cleanedQuery = cleaned,
                )?.let {
                    return@coroutineScope result(
                        it.kind,
                        it.place,
                        candidatesFrom(
                            it,
                            settlements.places,
                            biased.places,
                            unbounded.places,
                            photon.places,
                        ),
                    )
                }

                val failed = settlements.failed || biased.failed || unbounded.failed || photon.failed
                // Shapes only (status, body size, result count): enough to tell
                // a blocked, empty or unparsable answer apart, with no place text.
                Log.i(
                    LOG_TAG,
                    "geocode miss: qlen=${cleaned.length} s=${settlements.shape()} " +
                        "b=${biased.shape()} u=${unbounded.shape()} p=${photon.shape()}",
                )
                result(if (failed) "http-error" else "none", place = null, candidates = emptyList())
            }
        }
    }

    /**
     * R9a: destination candidates for the cockpit, best first, from the same
     * source that answered [search]. Never logs and never returns more than
     * [limit].
     */
    suspend fun searchCandidates(
        query: String,
        near: IduCarRoutePoint?,
        limit: Int = 3,
        places: IduCarPlacesSource? = null,
    ): List<IduCarGeocodedPlace> {
        if (limit <= 0) return emptyList()
        return searchDetailed(query, near, places).candidates.take(limit)
    }

    /** Results of the winning source, the chosen place first. */
    internal fun candidatesFrom(
        choice: Choice,
        settlements: List<IduCarGeocodedPlace>,
        biased: List<IduCarGeocodedPlace>,
        unbounded: List<IduCarGeocodedPlace>,
        photon: List<IduCarGeocodedPlace>,
    ): List<IduCarGeocodedPlace> {
        val source = when (choice.kind) {
            "settlement" -> settlements
            "biased" -> biased
            "unbounded" -> unbounded
            "photon" -> photon
            else -> emptyList()
        }
        return listOf(choice.place) + source.filterNot { candidate ->
            candidate.label.equals(choice.place.label, ignoreCase = true) &&
                candidate.latitude == choice.place.latitude &&
                candidate.longitude == choice.place.longitude
        }
    }

    /**
     * R9d: finds a house number in the cleaned query. A number is a 1-5 digit
     * token after the street words ("presidente ibañez 2191"), or one marked
     * with "número", "#" or "N°". "11 de septiembre" is a street name, not a
     * house: a number followed by "de" is skipped. The street is the text
     * without the number; text after the number or after the spoken comma is
     * the city.
     */
    fun detectHouseNumber(cleaned: String): IduCarHouseQuery? {
        val text = cleaned.trim()
        if (text.isEmpty()) return null
        val comma = text.indexOf(',')
        val head = (if (comma >= 0) text.substring(0, comma) else text).trim()
        val tailCity = if (comma >= 0) {
            text.substring(comma + 1)
                .trim()
                .trimEnd(*TRAILING_DECORATION)
                .takeIf { it.isNotEmpty() }
        } else {
            null
        }
        if (head.isEmpty()) return null

        HOUSE_MARKER.find(head)?.let { marker ->
            return houseQuery(marker.groupValues[1], head, marker.range.first, marker.range.last, tailCity)
        }

        for (candidate in HOUSE_NUMBER.findAll(head).toList().asReversed()) {
            val before = head.substring(0, candidate.range.first)
            val after = head.substring(candidate.range.last + 1)
            if (before.none { it.isLetter() } && after.none { it.isLetter() }) continue
            // A date-like number belongs to the street name.
            if (DATE_CONNECTOR.containsMatchIn(after)) continue
            return houseQuery(candidate.value, head, candidate.range.first, candidate.range.last, tailCity)
        }
        return null
    }

    private fun houseQuery(
        number: String,
        head: String,
        start: Int,
        end: Int,
        tailCity: String?,
    ): IduCarHouseQuery? {
        val before = head.substring(0, start).trim().trimEnd(*TRAILING_DECORATION)
        val after = head.substring(end + 1).trim().trimStart(*LEADING_DECORATION)
        val street = before.ifEmpty { after }
        if (street.none { it.isLetter() }) return null
        val city = tailCity ?: after
            .trimEnd(*TRAILING_DECORATION)
            .takeIf { before.isNotEmpty() && it.isNotEmpty() }
        return IduCarHouseQuery(number = number, street = street, city = city)
    }

    /**
     * R9d: true only when the result is the house itself, not the street or a
     * neighbourhood: a matching housenumber or a house/building addresstype.
     */
    fun isHouseLevel(place: IduCarGeocodedPlace, number: String): Boolean {
        val wanted = normalizeHouseNumber(number)
        if (wanted.isNotEmpty() && normalizeHouseNumber(place.houseNumber.orEmpty()) == wanted) {
            return true
        }
        val type = place.osmValue?.lowercase(Locale.ROOT)
        return type != null && type in HOUSE_LEVEL_TYPES
    }

    /** First house-level result; the exact housenumber wins over a plain building. */
    fun selectHouseMatch(
        places: List<IduCarGeocodedPlace>,
        house: IduCarHouseQuery,
    ): IduCarGeocodedPlace? {
        val houseLevel = places.filter { isHouseLevel(it, house.number) }
        val wanted = normalizeHouseNumber(house.number)
        return houseLevel.firstOrNull { normalizeHouseNumber(it.houseNumber.orEmpty()) == wanted }
            ?: houseLevel.firstOrNull()
    }

    /** Photon house results must also name the street the query asked for. */
    fun selectPhotonHouse(
        places: List<IduCarGeocodedPlace>,
        house: IduCarHouseQuery,
    ): IduCarGeocodedPlace? {
        val onStreet = places.filter { photonMatches(it, house.street) }
        return selectHouseMatch(onStreet, house)
    }

    private fun normalizeHouseNumber(value: String): String =
        normalizeForCompare(value).replace(" ", "")

    private fun dedupeCandidates(
        chosen: IduCarGeocodedPlace,
        source: List<IduCarGeocodedPlace>,
    ): List<IduCarGeocodedPlace> = listOf(chosen) + source.filterNot { candidate ->
        candidate.label.equals(chosen.label, ignoreCase = true) &&
            candidate.latitude == chosen.latitude &&
            candidate.longitude == chosen.longitude
    }

    private fun result(
        kind: String,
        place: IduCarGeocodedPlace?,
        candidates: List<IduCarGeocodedPlace>,
    ): IduCarGeocodeResult {
        logOutcome(kind, place)
        return IduCarGeocodeResult(place = place, candidates = candidates, kind = kind)
    }

    /** One resolved place and the source that produced it, for the log line. */
    data class Choice(
        val place: IduCarGeocodedPlace,
        val kind: String,
    )

    /**
     * The name-match half of [choosePlace]: an exact settlement, then a biased
     * result whose name contains the query, then an unbounded one. Search
     * returns here as soon as one of them resolves.
     */
    fun chooseNameMatch(
        settlements: List<IduCarGeocodedPlace>,
        biased: List<IduCarGeocodedPlace>,
        unbounded: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): Choice? {
        // A city wins outright ("osorno" is the city, not the volcano nearby).
        // A smaller settlement with the same name as a common word loses to a
        // local match: "hospital" is the local hospital, not the town of
        // Hospital near Santiago.
        val settlement = selectSettlement(settlements, cleanedQuery)
        if (settlement != null && settlement.osmValue == "city") return Choice(settlement, "settlement")
        selectContaining(biased, cleanedQuery)?.let { return Choice(it, "biased") }
        settlement?.let { return Choice(it, "settlement") }
        selectContaining(unbounded, cleanedQuery)?.let { return Choice(it, "unbounded") }
        return null
    }

    /**
     * R8b: the whole fallback order once every source has answered. A fuzzy
     * Photon match comes before the old first-result fallbacks, so a biased
     * result that does not carry the query no longer wins immediately.
     */
    fun choosePlace(
        settlements: List<IduCarGeocodedPlace>,
        biased: List<IduCarGeocodedPlace>,
        unbounded: List<IduCarGeocodedPlace>,
        photon: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): Choice? {
        chooseNameMatch(settlements, biased, unbounded, cleanedQuery)?.let { return it }
        selectPhoton(photon, cleanedQuery)?.let { return Choice(it, "photon") }
        biased.firstOrNull()?.let { return Choice(it, "biased") }
        unbounded.firstOrNull()?.let { return Choice(it, "unbounded") }
        settlements.firstOrNull()?.let { return Choice(it, "settlement") }
        return null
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

    /** First result whose name contains the query, ignoring case and accents. */
    fun selectContaining(
        results: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): IduCarGeocodedPlace? {
        val wanted = normalizeForCompare(cleanedQuery)
        if (wanted.isEmpty()) return null
        return results.firstOrNull { normalizeForCompare(it.label).contains(wanted) }
    }

    /**
     * R8b: a Photon name is accepted when it starts with the cleaned query or
     * sits within a small edit distance of it. Speech recognition tends to drop
     * or swap one letter ("punta arena", "temuko"); anything further away is a
     * different place ("Puerto Octay" for "osorno").
     */
    fun photonAccepts(name: String, cleanedQuery: String): Boolean {
        val wanted = normalizeForCompare(cleanedQuery)
        if (wanted.isEmpty()) return false
        val candidate = normalizeForCompare(name)
        if (candidate.isEmpty()) return false
        if (candidate.startsWith(wanted)) return true
        val allowedEdits = if (wanted.length >= 10) 3 else 2
        return editDistance(candidate, wanted) <= allowedEdits
    }

    /**
     * R8c: a Photon feature matches a POI, street or address when at least
     * 60 % of the meaningful query tokens appear in its name + street + city,
     * or when the R8b fuzzy name rule holds. Stopwords and numbers never count
     * as query tokens; the number is handled as a house number instead.
     */
    fun photonMatches(place: IduCarGeocodedPlace, cleanedQuery: String): Boolean {
        val wanted = meaningfulTokens(cleanedQuery)
        if (wanted.isEmpty()) return false
        val candidate = featureTokens(place)
        val matched = wanted.count { it in candidate }
        return matched * 5 >= wanted.size * 3 || photonAccepts(place.label, cleanedQuery)
    }

    /**
     * Picks the Photon feature that best answers the query. A fuzzy full-name
     * match wins over token coverage, so "punta arena" keeps resolving to
     * Punta Arenas instead of any place that merely repeats both words. With
     * a house number, a matching address feature beats the bare street.
     */
    fun selectPhoton(
        results: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): IduCarGeocodedPlace? {
        val wanted = meaningfulTokens(cleanedQuery)
        if (wanted.isEmpty()) return null
        val accepted = results.filter { photonMatches(it, cleanedQuery) }
        if (accepted.isEmpty()) return null
        // Equal spellings tie-break on the place size: "punta arena" means the
        // city of Punta Arenas, not the hamlet of the same name near Ancud
        // that the location bias ranks first.
        val fuzzy = accepted
            .filter { photonAccepts(it.label, cleanedQuery) }
            .minWithOrNull(
                compareBy<IduCarGeocodedPlace> {
                    editDistance(normalizeForCompare(it.label), normalizeForCompare(cleanedQuery))
                }.thenBy { placeRank(it.osmValue) },
            )
        val winner = fuzzy ?: accepted.maxByOrNull { matchedTokens(it, wanted) } ?: return null
        return preferHouseNumber(winner, accepted, cleanedQuery)
    }

    /** The accepted feature with a matching house number, when one exists. */
    private fun preferHouseNumber(
        winner: IduCarGeocodedPlace,
        accepted: List<IduCarGeocodedPlace>,
        cleanedQuery: String,
    ): IduCarGeocodedPlace {
        val wantedHouse = HOUSE_NUMBER.find(cleanedQuery)?.value ?: return winner
        if (!winner.isStreet()) return winner
        return accepted.firstOrNull { candidate ->
            candidate.houseNumber != null &&
                normalizeForCompare(candidate.houseNumber) == normalizeForCompare(wantedHouse)
        } ?: winner
    }

    private fun matchedTokens(place: IduCarGeocodedPlace, wanted: List<String>): Int {
        val candidate = featureTokens(place)
        return wanted.count { it in candidate }
    }

    private fun IduCarGeocodedPlace.isStreet(): Boolean =
        osmKey == "highway" || osmValue in STREET_OSM_VALUES

    private fun featureTokens(place: IduCarGeocodedPlace): Set<String> =
        meaningfulTokens(
            listOfNotNull(place.label, place.street, place.city).joinToString(" "),
        ).toSet()

    private fun meaningfulTokens(value: String): List<String> =
        normalizeForCompare(value)
            .split(TOKEN_SPLIT)
            .filter { it.isNotEmpty() && it !in STOPWORDS && it.toLongOrNull() == null }

    /** Lower is larger: cities before towns, villages and hamlets; other features last. */
    fun placeRank(osmValue: String?): Int = when (osmValue) {
        "city" -> 0
        "town" -> 1
        "village" -> 2
        "suburb", "neighbourhood", "quarter" -> 3
        "hamlet", "locality", "isolated_dwelling" -> 4
        else -> 5
    }

    /** Levenshtein distance; two rows, no allocations inside the loops. */
    fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(current[j - 1] + 1, previous[j] + 1, substitution)
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    /** Reads every Nominatim result that carries a usable point and name. */
    fun parseAll(raw: String): List<IduCarGeocodedPlace> = runCatching {
        Json.parseToJsonElement(raw).jsonArray.mapNotNull { element ->
            val first = element.jsonObject
            val latitude = first["lat"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
            val longitude = first["lon"]?.jsonPrimitive?.content?.toDoubleOrNull() ?: return@mapNotNull null
            if (!latitude.isFinite() || !longitude.isFinite()) return@mapNotNull null
            val displayName = first["display_name"]?.jsonPrimitive?.content.orEmpty()
            val name = first["name"]?.jsonPrimitive?.content.orEmpty().trim()
            // R9d: addresstype/address.house_number tell a house from a street.
            val address = first["address"] as? JsonObject
            val houseNumber = address?.string("house_number")
            val road = address?.string("road")
            val city = address?.string("city")
                ?: address?.string("town")
                ?: address?.string("village")
            val label = when {
                houseNumber != null && road != null -> "$road $houseNumber"
                name.isNotEmpty() -> name
                else -> displayName.substringBefore(',').trim()
            }
            if (label.isEmpty()) return@mapNotNull null
            IduCarGeocodedPlace(
                latitude = latitude,
                longitude = longitude,
                label = label.take(80),
                houseNumber = houseNumber,
                street = road,
                city = city,
                osmValue = (first["addresstype"] ?: first["type"])?.jsonPrimitive?.content,
            )
        }
    }.getOrDefault(emptyList())

    /** Reads the first Nominatim result, or null when the answer is empty. */
    fun parse(raw: String): IduCarGeocodedPlace? = parseAll(raw).firstOrNull()

    /**
     * Reads Photon's GeoJSON: `features[].geometry.coordinates` is
     * `[lon, lat]` and the label is `properties.name`. Features without a
     * usable point or name are dropped; one malformed feature never discards
     * the rest of the answer.
     */
    fun parsePhotonAll(raw: String): List<IduCarGeocodedPlace> = runCatching {
        Json.parseToJsonElement(raw).jsonObject["features"]?.jsonArray.orEmpty().mapNotNull { element ->
            runCatching { parsePhotonFeature(element) }.getOrNull()
        }
    }.getOrDefault(emptyList())

    private fun parsePhotonFeature(element: JsonElement): IduCarGeocodedPlace? {
        val feature = element.jsonObject
        val properties = feature["properties"]?.jsonObject ?: return null
        val name = properties.string("name")
        val street = properties.string("street")
        val city = properties.string("city")
        val houseNumber = properties.string("housenumber")
        val baseLabel = name ?: street ?: return null
        // Address features carry the house number separately; keep it in the
        // spoken label when the name does not already include it.
        val label = if (houseNumber != null && !baseLabel.contains(houseNumber)) {
            "$baseLabel $houseNumber"
        } else {
            baseLabel
        }
        val coordinates = feature["geometry"]?.jsonObject
            ?.get("coordinates")?.jsonArray
            ?: return null
        val longitude = coordinates.getOrNull(0)?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: return null
        val latitude = coordinates.getOrNull(1)?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: return null
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        return IduCarGeocodedPlace(
            latitude = latitude,
            longitude = longitude,
            label = label.take(80),
            houseNumber = houseNumber,
            street = street,
            city = city,
            osmKey = properties.string("osm_key"),
            osmValue = properties.string("osm_value"),
        )
    }

    private fun JsonObject.string(key: String): String? =
        get(key)?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private data class GeocodeBatch(
        val places: List<IduCarGeocodedPlace>,
        val failed: Boolean,
        /** HTTP status, or 0 when no response arrived. Diagnostics only. */
        val status: Int = 0,
        /** Response body length, or -1 without a body. Diagnostics only. */
        val bodyChars: Int = -1,
        /** Exception class name when the call threw. Diagnostics only. */
        val error: String? = null,
    ) {
        /** Shape of the answer, never its content: "status/bodyChars/places[/error]". */
        fun shape(): String = buildString {
            append(status).append('/').append(bodyChars).append('/').append(places.size)
            if (error != null) append('/').append(error)
        }
    }

    private fun fetch(
        url: String,
        parse: (String) -> List<IduCarGeocodedPlace> = ::parseAll,
    ): GeocodeBatch = try {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                GeocodeBatch(emptyList(), failed = true, status = response.code)
            } else {
                val body = response.body?.string()
                if (body == null) {
                    GeocodeBatch(emptyList(), failed = true, status = response.code)
                } else {
                    GeocodeBatch(
                        parse(body),
                        failed = false,
                        status = response.code,
                        bodyChars = body.length,
                    )
                }
            }
        }
    } catch (error: Throwable) {
        GeocodeBatch(emptyList(), failed = true, error = error.javaClass.simpleName)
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
