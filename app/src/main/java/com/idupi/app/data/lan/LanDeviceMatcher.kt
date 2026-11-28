package com.idupi.app.data.lan

import java.text.Normalizer
import java.util.Locale

/** The one safe device for a spoken/typed name, or the ambiguity to report. */
data class LanDeviceMatch(
    val device: LanDevice?,
    val candidates: List<LanDevice>,
    val ambiguous: Boolean,
)

/**
 * Fuzzy device lookup for the `devices` command (lan-devices T1).
 *
 * Exact id or IP wins. Otherwise names and models are compared like the contact
 * matcher: accents/case ignored, exact tokens, prefix/containment, then edit
 * distance. One hit must reach [RESOLVE_THRESHOLD] and lead the next by
 * [REQUIRED_LEAD]; anything else is ambiguous and never receives a command.
 */
object LanDeviceMatcher {

    const val RESOLVE_THRESHOLD = 0.8
    const val REQUIRED_LEAD = 0.15

    private const val PREFIX_SCORE = 0.95
    private const val CONTAINMENT_SCORE = 0.9
    private const val MIN_LOOSE_TOKEN_CHARS = 3
    private const val EPSILON = 1e-9

    fun resolve(query: String, devices: List<LanDevice>): LanDeviceMatch {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return LanDeviceMatch(null, emptyList(), false)

        val exact = devices.firstOrNull {
            it.id.equals(trimmed, ignoreCase = true) || it.ip == trimmed
        }
        if (exact != null) return LanDeviceMatch(exact, listOf(exact), false)

        val queryTokens = tokens(trimmed)
        if (queryTokens.isEmpty()) return LanDeviceMatch(null, emptyList(), false)
        val scored = devices.map { device ->
            device to score(queryTokens, device)
        }
            .filter { it.second > 0.0 }
            .sortedWith(compareByDescending<Pair<LanDevice, Double>> { it.second }
                .thenBy { it.first.name })
        val ranked = scored.map { it.first }

        val best = scored.firstOrNull { it.second >= RESOLVE_THRESHOLD }
            ?: return LanDeviceMatch(null, ranked.take(MAX_REPORTED), false)
        val second = scored.firstOrNull { it.first !== best.first }
        val lead = if (second == null) 1.0 else best.second - second.second
        if (lead < REQUIRED_LEAD - EPSILON) {
            return LanDeviceMatch(null, ranked.take(MAX_REPORTED), true)
        }
        return LanDeviceMatch(best.first, ranked.take(MAX_REPORTED), false)
    }

    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .trim()

    fun tokens(text: String): List<String> =
        normalize(text).split(' ').filter { it.isNotEmpty() }

    private fun score(queryTokens: List<String>, device: LanDevice): Double {
        val haystack = tokens(
            listOfNotNull(device.name, device.model, device.manufacturer).joinToString(" ")
        )
        if (haystack.isEmpty()) return 0.0
        return queryTokens.sumOf { queryToken ->
            haystack.maxOf { nameToken -> tokenScore(queryToken, nameToken) }
        } / queryTokens.size
    }

    private fun tokenScore(queryToken: String, nameToken: String): Double {
        if (queryToken == nameToken) return 1.0
        val shorter = minOf(queryToken.length, nameToken.length)
        if (shorter >= MIN_LOOSE_TOKEN_CHARS) {
            if (nameToken.startsWith(queryToken) || queryToken.startsWith(nameToken)) {
                return PREFIX_SCORE
            }
            if (nameToken.contains(queryToken) || queryToken.contains(nameToken)) {
                return CONTAINMENT_SCORE
            }
        }
        val distance = levenshtein(queryToken, nameToken)
        val longest = maxOf(queryToken.length, nameToken.length)
        if (longest == 0) return 0.0
        return (1.0 - distance.toDouble() / longest).coerceAtLeast(0.0)
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val current = IntArray(b.length + 1)
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    current[j - 1] + 1,
                    previous[j] + 1,
                    previous[j - 1] + cost,
                )
            }
            previous = current
        }
        return previous[b.length]
    }

    private const val MAX_REPORTED = 5
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
}
