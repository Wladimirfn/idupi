package com.idupi.app.data.inbox.quiet

import java.util.concurrent.ConcurrentHashMap

/**
 * Conversations whose shade entry was posted by quiet mode (T7b).
 *
 * The entry shares the conversation notification id with the normal notifier,
 * so cancellation is the same call; this registry only limits the closure
 * listener to entries quiet mode actually posted, leaving non-quiet reminders
 * untouched. Process-local on purpose: a restart keeps the notification but
 * can re-post over it from the next capture.
 */
object QuietNoticeRegistry {

    private val conversations = ConcurrentHashMap.newKeySet<String>()

    fun mark(conversationKey: String) {
        if (conversationKey.isNotBlank()) conversations += conversationKey
    }

    fun forget(conversationKey: String) {
        conversations -= conversationKey
    }

    /** Whether IDUPI's own notice still stands for this conversation. */
    fun contains(conversationKey: String): Boolean = conversations.contains(conversationKey)

    /** True only the first time a close signal arrives for a quiet entry. */
    fun take(conversationKey: String): Boolean = conversations.remove(conversationKey)

    /** All quiet conversations, removing them; used when restoring the source apps. */
    fun drain(): Set<String> {
        val keys = conversations.toSet()
        conversations.clear()
        return keys
    }
}
