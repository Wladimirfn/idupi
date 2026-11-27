package com.idupi.app.data.inbox

import android.util.Log
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState

/**
 * Process-wide pending rows for the Navi bubble (notification-flow T3), the
 * same attach/detach discipline as [com.idupi.app.data.phone.bubble.SuggestionBubbleHost].
 *
 * The notification listener offers newly ready items once; the overlay claims
 * none: it renders [pending] and asks the host to remove a conversation when a
 * row is handled. A newer item of a conversation replaces its older row.
 */
object InboxAlertHost {

    private const val TAG = "IdupiBubble"

    private val lock = Any()

    private var listener: (() -> Unit)? = null
    private var pending = listOf<InboxItem>()

    fun attach(listener: () -> Unit) {
        synchronized(lock) { this.listener = listener }
        Log.i(TAG, "alert listener attached")
        listener.invoke()
    }

    fun detach() {
        synchronized(lock) { listener = null }
    }

    /**
     * Adds the offered items, replacing any older row of the same conversation.
     * Superseded, closed and promotion items never enter the bubble.
     */
    fun offer(items: List<InboxItem>) {
        if (items.isEmpty()) return
        val usable = items.filter(::isUsable)
        if (usable.isEmpty()) return
        val wake = synchronized(lock) {
            val replacedKeys = usable.mapTo(mutableSetOf()) {
                inboxConversationKey(it.app, it.conversation)
            }
            val kept = pending.filterNot {
                inboxConversationKey(it.app, it.conversation) in replacedKeys
            }
            pending = (kept + usable)
                .distinctBy { it.id }
                .sortedByDescending(InboxConversationGroups::newestMillis)
                .take(InboxAlertPolicy.MAX_ALERTS)
            listener
        }
        Log.i(TAG, "alerts offered=${items.size} pending=${pending.size}")
        wake?.invoke()
    }

    fun pending(): List<InboxItem> = synchronized(lock) { pending }

    /** A row was handled as a whole conversation; drop all of its rows. */
    fun removeConversation(conversationKey: String) {
        var changed = false
        var wake: (() -> Unit)? = null
        synchronized(lock) {
            val remaining = pending.filterNot {
                inboxConversationKey(it.app, it.conversation) == conversationKey
            }
            changed = remaining.size != pending.size
            if (changed) pending = remaining
            wake = listener
        }
        if (changed) wake?.invoke()
        Log.i(TAG, "alerts removed for a handled conversation")
    }

    fun clear() {
        synchronized(lock) { pending = emptyList() }
    }

    /**
     * Refreshes the pending rows with the latest server snapshots and drops
     * rows whose item is closed, gone, promotion or superseded. The listener
     * calls this on every poll, so a row also updates when a group digest
     * arrives after the item was first fed.
     */
    fun retainOpen(items: List<InboxItem>) {
        val openById = items
            .filter {
                it.state == InboxItemState.OPEN &&
                    !it.promotion &&
                    !it.isSuperseded
            }
            .associateBy { it.id }
        var changed = false
        var wake: (() -> Unit)? = null
        synchronized(lock) {
            val refreshed = pending
                .mapNotNull { old -> openById[old.id] }
                .sortedByDescending(InboxConversationGroups::newestMillis)
            changed = refreshed != pending
            if (changed) pending = refreshed
            wake = listener
        }
        if (changed) wake?.invoke()
    }

    fun isAttached(): Boolean = synchronized(lock) { listener != null }

    private fun isUsable(item: InboxItem): Boolean =
        item.id.isNotBlank() &&
            item.state == InboxItemState.OPEN &&
            !item.promotion &&
            !item.isSuperseded
}
