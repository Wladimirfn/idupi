package com.idupi.app.data.settings

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Pure "since" rules for the silenced chats (polish round T1).
 *
 * Old builds stored only the conversation keys; a key without a stored
 * timestamp is migrated to the moment the list is next written, while a
 * missing value on read renders as "antes" instead of inventing a date.
 */
object SilencedChats {

    const val LEGACY_LABEL = "antes"

    private val json = Json { ignoreUnknownKeys = true }

    fun sinceFor(
        keys: Set<String>,
        stored: Map<String, Long>,
        nowMillis: Long,
    ): Map<String, Long> = keys
        .filter { it.isNotBlank() }
        .distinct()
        .associateWith { key -> stored[key]?.takeIf { it > 0L } ?: nowMillis }

    fun encode(since: Map<String, Long>): String =
        json.encodeToString(SilencedSinceFile(since.filterValues { it > 0L }))

    fun decode(raw: String?): Map<String, Long> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            json.decodeFromString<SilencedSinceFile>(raw).values
                .filter { (key, value) -> key.isNotBlank() && value > 0L }
        }.getOrDefault(emptyMap())
    }

    /** Owner-facing date, or "antes" for entries from before the date existed. */
    fun sinceLabel(sinceMillis: Long, locale: Locale = Locale.getDefault()): String {
        if (sinceMillis <= 0L) return LEGACY_LABEL
        return runCatching {
            DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(sinceMillis))
        }.getOrDefault(LEGACY_LABEL)
    }

    /** Whole line under a silenced chat: "Desde el 28 nov 2026" / "Desde antes". */
    fun sinceLine(sinceMillis: Long, locale: Locale = Locale.getDefault()): String =
        if (sinceMillis <= 0L) "Desde antes" else "Desde el ${sinceLabel(sinceMillis, locale)}"
}

@Serializable
private data class SilencedSinceFile(
    val values: Map<String, Long> = emptyMap(),
)
