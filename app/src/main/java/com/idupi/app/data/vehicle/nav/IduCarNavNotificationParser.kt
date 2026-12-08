package com.idupi.app.data.vehicle.nav

import java.text.Normalizer
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Everything the parser needs from a navigation notification, as plain values.
 *
 * Keeping the input this small is what lets the Waze and Google Maps wording
 * rules be unit-tested on the JVM: the listener is the only place that touches
 * Android notification objects.
 */
data class IduCarNavNotification(
    val packageName: String,
    val category: String? = null,
    val title: String? = null,
    val text: String? = null,
    val subText: String? = null,
    val bigText: String? = null,
    val infoText: String? = null,
    val ongoing: Boolean = false,
)

/**
 * Tolerant parser for the navigation notifications of Waze and Google Maps.
 *
 * There are no real samples yet, so the parser scans every text field and
 * accepts Spanish and English wording, with or without accents. It returns a
 * reading only when it finds a distance or a known maneuver; a notification
 * with neither (for example "Waze se está ejecutando") is not guidance.
 */
object IduCarNavNotificationParser {

    const val WAZE_PACKAGE = "com.waze"
    const val GOOGLE_MAPS_PACKAGE = "com.google.android.apps.maps"

    private val sourceByPackage = mapOf(
        WAZE_PACKAGE to IduCarNavSource.WAZE,
        GOOGLE_MAPS_PACKAGE to IduCarNavSource.GOOGLE_MAPS,
    )

    private val COMBINING_MARKS = Regex("\\p{M}+")

    /** "1.200" as a Spanish metres thousands separator, not a decimal. */
    private val THOUSANDS_DOT = Regex("\\d{1,3}\\.\\d{3}")

    /** "300 m", "1,2 km", "0.3 mi", "500 ft". Longer units first. */
    private val DISTANCE = Regex(
        "(\\d+(?:[.,]\\d+)?)\\s*" +
            "(kilometros|kilometro|km|metros|metro|millas|milla|mi|pies|pie|ft|m)\\b",
    )

    private val U_TURN = Regex(
        "\\b(?:media vuelta|giro en u|gira en u|retorno|da la vuelta|u-turn|uturn)\\b",
    )
    private val ROUNDABOUT = Regex("\\b(?:rotonda|glorieta|roundabout)\\b")
    private val MERGE = Regex("\\b(?:incorporate|incorporacion|unete|merge)\\b")
    private val FORK = Regex("\\b(?:bifurcacion|fork)\\b")
    private val SLIGHT = Regex("\\b(?:ligeramente|levemente|slight|keep|mantente)\\b")
    private val SHARP = Regex("\\b(?:cerrada|pronunciada|sharp)\\b")
    private val LEFT = Regex("\\b(?:izquierda|left)\\b")
    private val RIGHT = Regex("\\b(?:derecha|right)\\b")
    private val STRAIGHT = Regex("\\b(?:continua|sigue|recto|derecho|continue|straight|head)\\b")
    private val ARRIVE = Regex(
        "\\b(?:llegaste|has llegado|destino|arrive|arrived|arriving|destination)\\b",
    )

    /**
     * The last maneuver token in a field is where the street instruction
     * starts. Anchoring there keeps the "a" of "a la izquierda" from being
     * mistaken for the "a" that introduces a street.
     */
    private val STREET_ANCHOR = Regex(
        "\\b(?:media vuelta|giro en u|gira en u|u-turn|uturn|vuelta|retorno|rotonda|" +
            "glorieta|roundabout|salida|exit|incorporate|incorporacion|unete|merge|" +
            "bifurcacion|fork|izquierda|derecha|left|right|slight|sharp|keep|mantente|" +
            "recto|derecho|continua|sigue|continue|straight|head|llegaste|destino|" +
            "arrive|arrived|arriving|destination)\\b",
    )

    private val STREET_PREPOSITION = Regex(
        "(?i)\\b(hacia|towards|toward|onto|on|por|en|a)\\s+([^\\n]{2,})$",
    )

    /** The same prepositions minus the bare "a", which is too ambiguous alone. */
    private val LEADING_STREET_PREPOSITION = Regex(
        "(?i)^(hacia|towards|toward|onto|on|por|en)\\s+([^\\n]{2,})$",
    )

    private val EXIT_NUMBER = Regex(
        "\\b(\\d{1,2})\\s*\\.?\\s*(?:st|nd|rd|th)?\\s*(?:a\\s*)?(?:salida|exit)\\b",
    )
    private val EXIT_AFTER_WORD = Regex("\\b(?:salida|exit)\\s*(\\d{1,2})\\b")
    private val EXIT_WORD = Regex(
        "\\b(primera|segunda|tercera|cuarta|quinta|sexta|first|second|third|fourth|fifth|sixth)\\b",
    )

    private val EXIT_WORDS = mapOf(
        "primera" to 1,
        "segunda" to 2,
        "tercera" to 3,
        "cuarta" to 4,
        "quinta" to 5,
        "sexta" to 6,
        "first" to 1,
        "second" to 2,
        "third" to 3,
        "fourth" to 4,
        "fifth" to 5,
        "sixth" to 6,
    )

    /** Waze -> WAZE, Google Maps -> GOOGLE_MAPS, anything else -> null. */
    fun sourceOf(packageName: String?): IduCarNavSource? {
        val normalized = packageName?.trim()?.lowercase(Locale.ROOT) ?: return null
        return sourceByPackage[normalized]
    }

    /**
     * Builds the next-turn reading for [notification], or null when the post
     * carries neither a distance nor a maneuver, or comes from an unknown app.
     */
    fun parse(
        notification: IduCarNavNotification,
        updatedElapsedMillis: Long,
    ): IduCarNextTurn? {
        val source = sourceOf(notification.packageName) ?: return null
        val fields = textFields(notification)
        val joined = fields.joinToString(" ")
        if (joined.isBlank()) return null

        val normalized = normalize(joined)
        val distanceMeters = parseDistanceMeters(joined)
        val maneuver = detectManeuver(normalized)
        if (distanceMeters == null && maneuver == null) return null

        val street = if (maneuver == null) {
            // A distance-only post ("En 300 m hay tráfico") has no turn, so a
            // preposition-led tail is not a street.
            null
        } else {
            fields.firstNotNullOfOrNull { streetAfterManeuver(it) }
                ?: fields.firstNotNullOfOrNull { field ->
                    // The fallback is only for a field dedicated to the street
                    // ("hacia Av. X"). A field that already has a maneuver token
                    // ("En la rotonda, toma la tercera salida") must not match its
                    // own leading preposition.
                    if (STREET_ANCHOR.containsMatchIn(normalize(field))) {
                        null
                    } else {
                        streetAfterLeadingPreposition(field)
                    }
                }
        }
        val roundaboutExit = if (maneuver == IduCarManeuver.ROUNDABOUT) {
            parseRoundaboutExit(normalized)
        } else {
            null
        }

        return IduCarNextTurn(
            maneuver = maneuver ?: IduCarManeuver.UNKNOWN,
            distanceMeters = distanceMeters,
            street = street,
            roundaboutExit = roundaboutExit,
            source = source,
            updatedElapsedMillis = updatedElapsedMillis,
        )
    }

    /** The first distance in [text], converted to metres; null when absent. */
    fun parseDistanceMeters(text: String): Int? {
        val match = DISTANCE.find(normalize(text)) ?: return null
        val unit = match.groupValues[2]
        val raw = match.groupValues[1]
        val value = when {
            // Spanish puts the thousands dot in metres ("1.200 m").
            (unit == "m" || unit == "metro" || unit == "metros") &&
                THOUSANDS_DOT.matches(raw) -> raw.replace(".", "").toDoubleOrNull()
            else -> raw.replace(',', '.').toDoubleOrNull()
        } ?: return null
        val meters = when (unit) {
            "km", "kilometro", "kilometros" -> value * 1_000.0
            "m", "metro", "metros" -> value
            "mi", "milla", "millas" -> value * 1_609.344
            "ft", "pie", "pies" -> value * 0.3048
            else -> return null
        }
        return meters.roundToInt()
    }

    /** The roundabout exit number in [text] ("salida 3", "3.ª salida", "3rd exit"). */
    fun parseRoundaboutExit(text: String): Int? {
        val normalized = normalize(text)
        EXIT_NUMBER.find(normalized)?.let { match ->
            match.groupValues[1].toIntOrNull()?.let { return it }
        }
        EXIT_AFTER_WORD.find(normalized)?.let { match ->
            match.groupValues[1].toIntOrNull()?.let { return it }
        }
        val word = EXIT_WORD.find(normalized)?.groupValues?.get(1) ?: return null
        return EXIT_WORDS[word]
    }

    private fun detectManeuver(text: String): IduCarManeuver? {
        if (U_TURN.containsMatchIn(text)) return IduCarManeuver.U_TURN
        if (ROUNDABOUT.containsMatchIn(text)) return IduCarManeuver.ROUNDABOUT
        if (MERGE.containsMatchIn(text)) return IduCarManeuver.MERGE

        val left = LEFT.containsMatchIn(text)
        val right = RIGHT.containsMatchIn(text)

        if (FORK.containsMatchIn(text)) {
            directional(left, right, IduCarManeuver.FORK_LEFT, IduCarManeuver.FORK_RIGHT)
                ?.let { return it }
        }
        if (SLIGHT.containsMatchIn(text)) {
            directional(left, right, IduCarManeuver.SLIGHT_LEFT, IduCarManeuver.SLIGHT_RIGHT)
                ?.let { return it }
        }
        if (SHARP.containsMatchIn(text)) {
            directional(left, right, IduCarManeuver.SHARP_LEFT, IduCarManeuver.SHARP_RIGHT)
                ?.let { return it }
        }
        if (left) return IduCarManeuver.LEFT
        if (right) return IduCarManeuver.RIGHT
        if (STRAIGHT.containsMatchIn(text)) return IduCarManeuver.STRAIGHT
        if (ARRIVE.containsMatchIn(text)) return IduCarManeuver.ARRIVE
        return null
    }

    private fun directional(
        left: Boolean,
        right: Boolean,
        leftResult: IduCarManeuver,
        rightResult: IduCarManeuver,
    ): IduCarManeuver? = when {
        left && !right -> leftResult
        right && !left -> rightResult
        left && right -> leftResult
        else -> null
    }

    private fun textFields(notification: IduCarNavNotification): List<String> =
        listOfNotNull(
            notification.title,
            notification.text,
            notification.subText,
            notification.bigText,
            notification.infoText,
        ).map { it.trim() }
            .filter { it.isNotEmpty() }

    private fun streetAfterManeuver(field: String): String? {
        val normalized = normalize(field)
        // Accent folding keeps one char per char for Latin text, so the offset
        // found in the normalized copy is valid in the original field, which
        // keeps the street's own accents for display.
        if (normalized.length != field.length) return null
        val anchor = STREET_ANCHOR.findAll(normalized).lastOrNull() ?: return null
        val start = (anchor.range.last + 1).coerceAtMost(field.length)
        if (start >= field.length) return null
        val match = STREET_PREPOSITION.find(field.substring(start)) ?: return null
        return cleanStreet(match.groupValues[2])
    }

    private fun streetAfterLeadingPreposition(field: String): String? {
        val trimmed = field.trim().trimStart(',', ';', '·', '-', '–', '—', ' ')
        val match = LEADING_STREET_PREPOSITION.find(trimmed) ?: return null
        return cleanStreet(match.groupValues[2])
    }

    private fun cleanStreet(raw: String): String? {
        var value = raw.trim()
        val normalized = normalize(value)
        if (normalized.length != value.length) return null
        // A notification can put the distance after the street ("hacia Av. X, 300 m").
        val distance = DISTANCE.find(normalized)
        if (distance != null && distance.range.first > 0) {
            value = value.substring(0, distance.range.first)
        }
        value = value.trim().trim(',', ';', '·', '-', '–', '—', ':', ' ', '"', '\'')
        if (value.isEmpty()) return null
        if (DISTANCE.matches(normalize(value))) return null
        return value
    }

    private fun normalize(value: String): String =
        Normalizer.normalize(value.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace('ª', ' ')
            .replace('º', ' ')
}
