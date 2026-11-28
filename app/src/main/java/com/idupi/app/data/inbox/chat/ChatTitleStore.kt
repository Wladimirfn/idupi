package com.idupi.app.data.inbox.chat

import android.content.Context
import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.phone.contacts.ContactCandidate
import com.idupi.app.data.phone.contacts.ContactMatcher
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * One chat title captured from a notification (agent direct actions T3).
 * [conversationKey] is the same `app|conversation` key the reply registry and
 * the inbox use, so the `message` command can go from a spoken name to a live
 * reply action.
 */
@Serializable
data class ChatTitleRecord(
    val app: String,
    val title: String,
    val conversationKey: String,
    val lastSeenMillis: Long,
)

/**
 * Pure persistence rules for the chat-title source.
 *
 * Bounded on purpose: this is a matching hint, not a contact database. A title
 * seen again replaces its old row and moves to the front; the oldest rows fall
 * off past [MAX_RECORDS].
 */
object ChatTitleIndex {

    const val MAX_RECORDS = 300

    fun record(
        existing: List<ChatTitleRecord>,
        app: String,
        title: String,
        atMillis: Long,
        max: Int = MAX_RECORDS,
    ): List<ChatTitleRecord> {
        val cleanApp = app.trim()
        val cleanTitle = title.trim()
        if (cleanApp.isEmpty() || cleanTitle.isEmpty()) return existing
        val key = inboxConversationKey(cleanApp, cleanTitle)
        val record = ChatTitleRecord(
            app = cleanApp,
            title = cleanTitle,
            conversationKey = key,
            lastSeenMillis = atMillis,
        )
        return (existing.filterNot { it.conversationKey == key } + record)
            .sortedByDescending { it.lastSeenMillis }
            .take(max.coerceAtLeast(1))
    }

    fun candidates(records: List<ChatTitleRecord>): List<ContactCandidate> =
        records.map {
            ContactCandidate(
                name = it.title,
                sources = setOf(ContactMatcher.SOURCE_CHATS),
            )
        }
}

@Serializable
private data class ChatTitleFile(val titles: List<ChatTitleRecord> = emptyList())

/** Corrupt or hand-edited JSON reads as "nothing captured", never crashes. */
object ChatTitleCodec {

    private val json = Json { ignoreUnknownKeys = true }

    fun encode(records: List<ChatTitleRecord>): String =
        json.encodeToString(ChatTitleFile(records))

    fun decode(raw: String?): List<ChatTitleRecord> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<ChatTitleFile>(raw).titles }
            .getOrDefault(emptyList())
            .filter {
                it.app.isNotBlank() &&
                    it.title.isNotBlank() &&
                    it.conversationKey.isNotBlank() &&
                    it.lastSeenMillis > 0
            }
            .sortedByDescending { it.lastSeenMillis }
            .take(ChatTitleIndex.MAX_RECORDS)
    }
}

/**
 * Process-wide chat-title source backed by SharedPreferences. The listener
 * records; the `contacts` and `message` executors read. `apply()` updates the
 * in-memory value synchronously, which is what a reader in this process needs;
 * the disk write is only for the next process.
 */
class ChatTitleStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    @Synchronized
    fun record(app: String, title: String, atMillis: Long = System.currentTimeMillis()) {
        val records = ChatTitleIndex.record(records(), app, title, atMillis)
        preferences.edit().putString(KEY_TITLES, ChatTitleCodec.encode(records)).apply()
    }

    fun records(): List<ChatTitleRecord> =
        ChatTitleCodec.decode(preferences.getString(KEY_TITLES, null))

    fun candidates(): List<ContactCandidate> = ChatTitleIndex.candidates(records())

    private companion object {
        const val PREFERENCES_NAME = "idupi_chat_titles"
        const val KEY_TITLES = "titles"
    }
}
