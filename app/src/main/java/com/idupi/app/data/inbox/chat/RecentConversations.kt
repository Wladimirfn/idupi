package com.idupi.app.data.inbox.chat

import com.idupi.app.data.inbox.InboxSession
import com.idupi.app.domain.model.InboxApp

/**
 * One conversation offered by "Agregar chat" (polish round T1).
 * [appLabel] is the preset/PackageManager name available without a captured
 * item, and [title] is the chat title the listener already recorded.
 */
data class RecentConversation(
    val conversationKey: String,
    val app: String,
    val appLabel: String,
    val title: String,
    val lastSeenMillis: Long,
)

/**
 * Pure merge for the silenced-chat picker (polish round T1).
 *
 * The durable chat-title store knows every conversation the source app posted,
 * while [InboxSession] covers the current process even before a title was
 * persisted. Both are hints: a conversation already silenced is omitted, and
 * the newest title wins so the picker never shows a stale name.
 */
object RecentConversations {

    const val DEFAULT_LIMIT = 12

    fun merge(
        titles: List<ChatTitleRecord> = emptyList(),
        session: List<InboxSession.Entry> = emptyList(),
        silenced: Set<String> = emptySet(),
        limit: Int = DEFAULT_LIMIT,
    ): List<RecentConversation> {
        val byKey = LinkedHashMap<String, RecentConversation>()

        fun offer(key: String, app: String, title: String, lastSeenMillis: Long) {
            if (key.isBlank() || app.isBlank() || title.isBlank()) return
            if (key in silenced) return
            val existing = byKey[key]
            if (existing != null && existing.lastSeenMillis > lastSeenMillis) return
            byKey[key] = RecentConversation(
                conversationKey = key,
                app = app,
                appLabel = InboxApp.labelFor(app),
                title = title.trim(),
                lastSeenMillis = lastSeenMillis,
            )
        }

        titles.forEach { record ->
            offer(record.conversationKey, record.app, record.title, record.lastSeenMillis)
        }
        session.forEach { entry ->
            offer(entry.conversationKey, entry.app, entry.conversation, entry.lastSeenMillis)
        }

        return byKey.values
            .sortedWith(
                compareByDescending<RecentConversation> { it.lastSeenMillis }
                    .thenBy { it.appLabel.lowercase() }
                    .thenBy { it.title.lowercase() }
            )
            .take(limit.coerceAtLeast(1))
    }
}
