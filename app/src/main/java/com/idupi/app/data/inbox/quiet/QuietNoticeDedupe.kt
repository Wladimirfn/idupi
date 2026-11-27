package com.idupi.app.data.inbox.quiet

import com.idupi.app.data.inbox.BoundedLru

/**
 * Decides whether a quiet capture is a new message worth an audible IDUPI
 * notice (T7b). Chat apps re-post the same notification when they refresh it
 * (group summary updates, read state, a second device), and each re-post
 * reaches the listener as a fresh capture; without this filter IDUPI would
 * ring again for a message already announced. Only the last announced text per
 * conversation is kept (as a hash, never the text itself).
 */
internal class QuietNoticeDedupe(capacity: Int = DEFAULT_CAPACITY) {

    private val lastAnnounced = BoundedLru<String, Int>(capacity)

    /** True when [text] differs from the last text announced for [conversationKey]. */
    @Synchronized
    fun shouldAnnounce(conversationKey: String, text: String): Boolean {
        if (conversationKey.isBlank()) return false
        val fingerprint = text.trim().hashCode()
        if (lastAnnounced.get(conversationKey) == fingerprint) return false
        lastAnnounced.put(conversationKey, fingerprint)
        return true
    }

    /** The conversation was closed: its next message must ring again. */
    @Synchronized
    fun forget(conversationKey: String) {
        lastAnnounced.remove(conversationKey)
    }

    companion object {
        const val DEFAULT_CAPACITY = 200

        /** Process-wide instance shared by the listener and the closure watch. */
        val shared = QuietNoticeDedupe()
    }
}
