package com.idupi.app.data.calendar

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where a durable auto-accept write stands. */
enum class CalendarAutoAcceptMarkerState(val wire: String) {
    /** The event exists locally; the PC has not confirmed the approved decision yet. */
    PENDING("pending"),

    /** The PC confirmed the approved decision (or the proposal already carried it). */
    SETTLED("settled"),

    /** The owner undid the insert; the reject has not reached the PC yet. */
    UNDONE("undone"),

    ;

    companion object {
        fun from(value: String?): CalendarAutoAcceptMarkerState? =
            entries.firstOrNull { it.wire == value }
    }
}

/** One durable proposalId -> eventId marker: the guard against a duplicate insert. */
data class CalendarAutoAcceptMarker(
    val eventId: String,
    val state: CalendarAutoAcceptMarkerState,
)

/**
 * Durable proposalId -> marker map (calendar auto-accept A04).
 *
 * The in-memory set the reporter used before only protected one process: an
 * insert whose decision post failed came back eligible after a restart. This
 * store survives the process so the same proposal is retried instead of
 * written twice. Reads and writes are synchronous so the reporter sees a
 * marker immediately after the insert.
 */
interface CalendarAutoAcceptMarkerStore {

    fun marker(proposalId: String): CalendarAutoAcceptMarker?

    fun markers(): Map<String, CalendarAutoAcceptMarker>

    fun put(proposalId: String, marker: CalendarAutoAcceptMarker)

    fun remove(proposalId: String)
}

/** Per-reporter default: same one-process behavior, no Android dependency. */
class MemoryCalendarAutoAcceptMarkerStore : CalendarAutoAcceptMarkerStore {

    private val entries = linkedMapOf<String, CalendarAutoAcceptMarker>()

    @Synchronized
    override fun marker(proposalId: String): CalendarAutoAcceptMarker? = entries[proposalId]

    @Synchronized
    override fun markers(): Map<String, CalendarAutoAcceptMarker> = entries.toMap()

    @Synchronized
    override fun put(proposalId: String, marker: CalendarAutoAcceptMarker) {
        if (proposalId.isBlank()) return
        entries[proposalId] = marker
    }

    @Synchronized
    override fun remove(proposalId: String) {
        entries.remove(proposalId)
    }
}

/**
 * SharedPreferences-backed markers, the project's pattern for small stores
 * (`DeliverySavedStore`, `ChatTitleStore`). `apply()` updates the in-memory
 * value synchronously, so the reporting loop never races its own write; the
 * disk copy is what the next process reads.
 */
class SharedPreferencesCalendarAutoAcceptMarkerStore(
    context: Context,
) : CalendarAutoAcceptMarkerStore {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun marker(proposalId: String): CalendarAutoAcceptMarker? =
        if (proposalId.isBlank()) null else decode(preferences.getString(key(proposalId), null))

    override fun markers(): Map<String, CalendarAutoAcceptMarker> =
        preferences.all.mapNotNull { (preferenceKey, value) ->
            if (!preferenceKey.startsWith(KEY_PREFIX)) return@mapNotNull null
            val marker = decode(value as? String) ?: return@mapNotNull null
            preferenceKey.removePrefix(KEY_PREFIX) to marker
        }.toMap()

    override fun put(proposalId: String, marker: CalendarAutoAcceptMarker) {
        if (proposalId.isBlank()) return
        preferences.edit().putString(key(proposalId), encode(marker)).apply()
    }

    override fun remove(proposalId: String) {
        if (proposalId.isBlank()) return
        preferences.edit().remove(key(proposalId)).apply()
    }

    private fun key(proposalId: String): String = KEY_PREFIX + proposalId

    private fun encode(marker: CalendarAutoAcceptMarker): String =
        json.encodeToString(
            StoredMarker(eventId = marker.eventId, state = marker.state.wire),
        )

    private fun decode(raw: String?): CalendarAutoAcceptMarker? {
        if (raw.isNullOrBlank()) return null
        val stored = runCatching { json.decodeFromString<StoredMarker>(raw) }.getOrNull()
            ?: return null
        val state = CalendarAutoAcceptMarkerState.from(stored.state) ?: return null
        return CalendarAutoAcceptMarker(eventId = stored.eventId, state = state)
    }

    @Serializable
    private data class StoredMarker(
        val eventId: String = "",
        val state: String = "pending",
    )

    private companion object {
        const val PREFERENCES_NAME = "idupi_calendar_auto_accept"
        const val KEY_PREFIX = "marker_"

        val json = Json { ignoreUnknownKeys = true }
    }
}
