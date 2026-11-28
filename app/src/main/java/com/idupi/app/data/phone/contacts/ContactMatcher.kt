package com.idupi.app.data.phone.contacts

import java.text.Normalizer
import java.util.Locale

/** One name the phone can send to, with where it came from. */
data class ContactCandidate(
    val name: String,
    val sources: Set<String> = emptySet(),
    /** E.164-ish number from Android Contacts; null for chat-only rows. */
    val phoneNumber: String? = null,
    /** Live/persisted chat key (`app|conversation`) when the source is a chat. */
    val conversationKey: String? = null,
)

/** One scored, merged name. */
data class ContactMatch(
    val name: String,
    val score: Double,
    val sources: Set<String>,
    val phoneNumber: String? = null,
    val conversationKey: String? = null,
) {
    val hasPhone: Boolean get() = !phoneNumber.isNullOrBlank()
}

/**
 * Result of resolving one spoken name.
 *
 * [match] is null when nothing reaches the threshold (not found) or when the
 * best hit does not lead the next one enough (ambiguous). Only a [match] may
 * receive a message.
 */
data class ContactResolution(
    val match: ContactMatch?,
    val candidates: List<ContactMatch>,
    val ambiguous: Boolean,
)

/**
 * Tolerant contact matcher for dictated names (agent direct actions T3).
 *
 * Dictation mangles names: the owner said "mi cachonín amada" and "mi cachonin
 * llamada" for "Mi Canchonini Amada 🥰❤️". Matching is case/accent/emoji
 * insensitive, token by token: exact, prefix/containment, then per-token edit
 * distance. A name resolves only with one hit >= [RESOLVE_THRESHOLD] that leads
 * the next by [REQUIRED_LEAD]; anything else is ambiguous and never receives a
 * message.
 */
object ContactMatcher {

    const val SOURCE_CONTACTS = "contacts"
    const val SOURCE_CHATS = "chats"

    const val RESOLVE_THRESHOLD = 0.8
    const val REQUIRED_LEAD = 0.15

    private const val PREFIX_SCORE = 0.95
    private const val CONTAINMENT_SCORE = 0.9
    private const val MIN_LOOSE_TOKEN_CHARS = 3
    private const val EPSILON = 1e-9

    /**
     * Every distinct name scored against [query], best first. Duplicate names
     * from Contacts and chat titles merge their sources and keep a phone.
     */
    fun rank(query: String, candidates: List<ContactCandidate>): List<ContactMatch> {
        val queryTokens = tokens(query)
        if (queryTokens.isEmpty()) return emptyList()
        val merged = LinkedHashMap<String, ContactCandidate>()
        for (candidate in candidates) {
            val key = normalize(candidate.name)
            if (key.isEmpty()) continue
            val existing = merged[key]
            merged[key] = if (existing == null) {
                candidate
            } else {
                existing.copy(
                    sources = existing.sources + candidate.sources,
                    phoneNumber = existing.phoneNumber
                        ?: candidate.phoneNumber?.takeIf { it.isNotBlank() },
                    conversationKey = existing.conversationKey
                        ?: candidate.conversationKey?.takeIf { it.isNotBlank() },
                )
            }
        }
        return merged.values.mapNotNull { candidate ->
            val nameTokens = tokens(candidate.name)
            if (nameTokens.isEmpty()) return@mapNotNull null
            val score = queryTokens.sumOf { queryToken ->
                nameTokens.maxOf { nameToken -> tokenScore(queryToken, nameToken) }
            } / queryTokens.size
            ContactMatch(
                name = candidate.name,
                score = score.coerceIn(0.0, 1.0),
                sources = candidate.sources,
                phoneNumber = candidate.phoneNumber,
                conversationKey = candidate.conversationKey,
            )
        }
            .filter { it.score > 0.0 }
            .sortedWith(compareByDescending<ContactMatch> { it.score }.thenBy { it.name })
    }

    /** The one safe match for [query], or the ambiguity the caller reports. */
    fun resolve(query: String, candidates: List<ContactCandidate>): ContactResolution {
        val ranked = rank(query, candidates)
        val best = ranked.firstOrNull { it.score >= RESOLVE_THRESHOLD }
        if (best == null) {
            return ContactResolution(match = null, candidates = ranked.take(MAX_REPORTED), ambiguous = false)
        }
        val second = ranked.firstOrNull { it !== best }
        val lead = if (second == null) 1.0 else best.score - second.score
        if (lead < REQUIRED_LEAD - EPSILON) {
            return ContactResolution(match = null, candidates = ranked.take(MAX_REPORTED), ambiguous = true)
        }
        return ContactResolution(match = best, candidates = ranked.take(MAX_REPORTED), ambiguous = false)
    }

    /** Case, accent and emoji insensitive words of [text]. */
    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .trim()

    fun tokens(text: String): List<String> =
        normalize(text).split(' ').filter { it.isNotEmpty() }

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
        val longest = maxOf(queryToken.length, nameToken.length)
        if (longest == 0) return 0.0
        val distance = editDistance(queryToken, nameToken)
        return (1.0 - distance.toDouble() / longest).coerceIn(0.0, 1.0)
    }

    private fun editDistance(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val substitution = previous[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = minOf(
                    previous[j] + 1,
                    current[j - 1] + 1,
                    substitution,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private const val MAX_REPORTED = 3
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
}
