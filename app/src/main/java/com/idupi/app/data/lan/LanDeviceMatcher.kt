package com.idupi.app.data.lan

import java.text.Normalizer
import java.util.Locale

/** The one safe device for a spoken/typed name, or the ambiguity to report. */
data class LanDeviceMatch(
    val home: HomeDevice?,
    val candidates: List<HomeDevice>,
    val ambiguous: Boolean,
) {
    val device: LanDevice? get() = home?.device
}

/**
 * Fuzzy home lookup for the `devices` command and Hogar (home-control T2).
 *
 * It understands the owner's shape: "la tele del cuarto", "el televisor del
 * living", "la LG", a nickname, the id or the IP. Kind and room words filter
 * the pool first; the rest is scored like the contact matcher (accent/case
 * ignored, exact tokens, prefix/containment, edit distance). A room with
 * several devices of the same kind uses the default device for that kind and
 * room; without one the result is ambiguous and never receives a command.
 */
object LanDeviceMatcher {

    const val RESOLVE_THRESHOLD = 0.8
    const val REQUIRED_LEAD = 0.15

    private const val PREFIX_SCORE = 0.95
    private const val CONTAINMENT_SCORE = 0.9
    private const val MIN_LOOSE_TOKEN_CHARS = 3
    private const val EPSILON = 1e-9
    private const val MAX_REPORTED = 5

    fun resolve(
        query: String,
        devices: List<HomeDevice>,
        defaultFor: (LanKind, String) -> String? = { _, _ -> null },
    ): LanDeviceMatch {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return LanDeviceMatch(null, emptyList(), false)
        val exact = devices.firstOrNull {
            it.device.id.equals(trimmed, ignoreCase = true) || it.device.ip == trimmed
        }
        if (exact != null) return LanDeviceMatch(exact, listOf(exact), false)

        val queryTokens = tokens(trimmed)
        if (queryTokens.isEmpty()) return LanDeviceMatch(null, emptyList(), false)
        val normalizedQuery = " " + normalize(trimmed) + " "
        val room = findRoom(normalizedQuery, devices)
        val kind = findKind(queryTokens)

        var pool = devices
        if (room != null) {
            pool = pool.filter {
                !it.room.isNullOrBlank() && normalize(it.room) == normalize(room)
            }
        }
        if (kind != null) pool = pool.filter { it.device.kind == kind }

        val stop = STOP_TOKENS + kindWords(kind) + (room?.let { tokens(it) } ?: emptyList())
        val nameTokens = queryTokens.filter { it !in stop }

        if (nameTokens.isEmpty() && (kind != null || room != null)) {
            if (pool.size == 1) return LanDeviceMatch(pool[0], pool, false)
            if (pool.size > 1) {
                val default = if (kind != null && room != null) defaultFor(kind, room) else null
                val chosen = default?.let { id -> pool.firstOrNull { it.device.id == id } }
                return if (chosen != null) {
                    LanDeviceMatch(chosen, pool, false)
                } else {
                    LanDeviceMatch(null, pool, true)
                }
            }
            return LanDeviceMatch(null, emptyList(), false)
        }

        if (pool.isEmpty()) return LanDeviceMatch(null, emptyList(), false)
        val scored = pool.map { it to score(nameTokens, it) }
            .filter { it.second > 0.0 }
            .sortedWith(
                compareByDescending<Pair<HomeDevice, Double>> { it.second }
                    .thenBy { it.first.displayName.lowercase(Locale.ROOT) }
            )
        val best = scored.firstOrNull { it.second >= RESOLVE_THRESHOLD }
            ?: return LanDeviceMatch(null, scored.map { it.first }.take(MAX_REPORTED), false)
        val second = scored.firstOrNull { it.first !== best.first }
        val lead = if (second == null) 1.0 else best.second - second.second
        if (lead < REQUIRED_LEAD - EPSILON) {
            return LanDeviceMatch(null, scored.map { it.first }.take(MAX_REPORTED), true)
        }
        return LanDeviceMatch(best.first, scored.map { it.first }.take(MAX_REPORTED), false)
    }

    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .trim()

    fun tokens(text: String): List<String> =
        normalize(text).split(' ').filter { it.isNotEmpty() }

    private fun findRoom(normalizedQuery: String, devices: List<HomeDevice>): String? =
        devices.mapNotNull { it.room }
            .filter { it.isNotBlank() }
            .distinctBy { normalize(it) }
            .sortedByDescending { tokens(it).size }
            .firstOrNull { room ->
                val normalized = normalize(room)
                normalized.isNotEmpty() && normalizedQuery.contains(" $normalized ")
            }

    private fun findKind(tokens: List<String>): LanKind? {
        for (token in tokens) {
            when (token) {
                in TV_WORDS -> return LanKind.TV
                in SPEAKER_WORDS -> return LanKind.SPEAKER
                in PLAYER_WORDS -> return LanKind.PLAYER
                in LIGHT_WORDS -> return LanKind.LIGHT
                in SWITCH_WORDS -> return LanKind.SWITCH
                in HUB_WORDS -> return LanKind.HUB
                in ROUTER_WORDS -> return LanKind.ROUTER
                in COMPUTER_WORDS -> return LanKind.COMPUTER
            }
        }
        return null
    }

    private fun kindWords(kind: LanKind?): List<String> = when (kind) {
        LanKind.TV -> TV_WORDS.toList()
        LanKind.SPEAKER -> SPEAKER_WORDS.toList()
        LanKind.PLAYER -> PLAYER_WORDS.toList()
        LanKind.LIGHT -> LIGHT_WORDS.toList()
        LanKind.SWITCH -> SWITCH_WORDS.toList()
        LanKind.HUB -> HUB_WORDS.toList()
        LanKind.ROUTER -> ROUTER_WORDS.toList()
        LanKind.COMPUTER -> COMPUTER_WORDS.toList()
        else -> emptyList()
    }

    private fun score(queryTokens: List<String>, home: HomeDevice): Double {
        val haystack = tokens(
            listOfNotNull(
                home.displayName,
                home.device.name,
                home.device.model,
                home.device.manufacturer,
            ).joinToString(" ")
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

    private val TV_WORDS = setOf("tele", "televisor", "television", "tv")
    private val SPEAKER_WORDS = setOf("parlante", "altavoz", "bocina", "speaker")
    private val PLAYER_WORDS = setOf("reproductor", "player", "chromecast")
    private val LIGHT_WORDS = setOf(
        "luz",
        "luces",
        "lampara",
        "foco",
        "ampolleta",
        "bombilla",
        "light",
        "tira",
        "led",
    )
    private val SWITCH_WORDS = setOf(
        "enchufe",
        "interruptor",
        "switch",
        "plug",
        "rele",
        "toma",
        "persiana",
    )
    private val HUB_WORDS = setOf("hub", "puente", "bridge", "domotica")
    private val ROUTER_WORDS = setOf("router", "modem")
    private val COMPUTER_WORDS = setOf("compu", "computadora", "computador", "pc")
    private val STOP_TOKENS = setOf(
        "la",
        "el",
        "los",
        "las",
        "de",
        "del",
        "en",
        "al",
        "a",
        "un",
        "una",
        "mi",
        "mis",
        "ese",
        "esa",
        "este",
        "esta",
    )
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
}
