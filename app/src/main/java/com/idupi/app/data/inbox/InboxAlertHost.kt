package com.idupi.app.data.inbox

import android.util.Log
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState

/**
 * Process-wide pending rows for the Navi bubble (notification-flow T3), the
 * same attach/detach discipline as [com.idupi.app.data.phone.bubble.SuggestionBubbleHost].
 *
 * The notification listener offers newly ready items once and pushes durable
 * local captures immediately; the overlay renders [pending] (one stacked row per
 * normalized conversation) and asks the host to remove a conversation when a
 * row is handled.
 */
object InboxAlertHost {

    private const val TAG = "IdupiBubble"

    private val lock = Any()

    private var listener: (() -> Unit)? = null
    private var pending = listOf<InboxItem>()
    private var saved = listOf<InboxItem>()
    private var windowVisible = false
    private var bubbleRoutingActive = false
    private var localState = InboxLocalNoticeState()

    fun setWindowVisible(visible: Boolean): Boolean = synchronized(lock) {
        if (windowVisible == visible) return@synchronized false
        windowVisible = visible
        true
    }

    fun hasVisibleWindow(): Boolean = synchronized(lock) { windowVisible }

    /**
     * Permanent bubble availability (accessibility connected + bubble & phone control
     * enabled). Stays true while the phone is locked so source channels do not thrash
     * on every screen lock/unlock and captured notifications stay off the Android shade.
     */
    fun setBubbleRoutingActive(active: Boolean): Boolean = synchronized(lock) {
        if (bubbleRoutingActive == active) return@synchronized false
        bubbleRoutingActive = active
        true
    }

    fun isBubbleRoutingActive(): Boolean = synchronized(lock) { bubbleRoutingActive || windowVisible }

    /** True when bubble routing is active and holds this durable capture (including while locked). */
    fun canDeliver(capture: CapturedMessage): Boolean = synchronized(lock) {
        (bubbleRoutingActive || windowVisible) &&
            saved.any { it.noticeIdentity() == capture.noticeIdentity() }
    }

    fun canShow(capture: CapturedMessage): Boolean = synchronized(lock) {
        windowVisible && displayRows().any { it.noticeIdentity() == capture.noticeIdentity() }
    }

    fun showSaved(state: InboxLocalNoticeState, silenced: Set<String>) {
        val normalizedSilenced = silenced.mapTo(mutableSetOf()) {
            InboxConversationNormalizer.normalizeCompositeKey(it)
        }
        val wake = synchronized(lock) {
            if (state.revision < localState.revision) return
            localState = state
            val next = state.items.filter {
                isUsable(it) &&
                    InboxConversationNormalizer.matchKey(it.app, it.conversation) !in normalizedSilenced
            }
            val kept = pending.filterNot(state::isDismissed)
            if (saved == next && pending == kept) return
            saved = next
            pending = kept
            listener
        }
        wake?.invoke()
    }

    fun attach(listener: () -> Unit) {
        synchronized(lock) { this.listener = listener }
        Log.i(TAG, "alert listener attached")
        listener.invoke()
    }

    fun detach() {
        synchronized(lock) {
            listener = null
            windowVisible = false
            bubbleRoutingActive = false
        }
    }

    /**
     * Adds the offered items, replacing any older row of the same conversation.
     * Superseded, closed and promotion items never enter the bubble.
     */
    fun offer(items: List<InboxItem>) {
        if (items.isEmpty()) return
        val wake = synchronized(lock) {
            val usable = items.filter { isUsable(it) && !localState.isDismissed(it) }
            if (usable.isEmpty()) return
            val replacedKeys = usable.mapTo(mutableSetOf()) {
                InboxConversationNormalizer.matchKey(it.app, it.conversation)
            }
            val kept = pending.filterNot {
                InboxConversationNormalizer.matchKey(it.app, it.conversation) in replacedKeys
            }
            pending = InboxAlertPolicy.rank((kept + usable).distinctBy { it.id })
                .take(InboxAlertPolicy.MAX_ALERTS)
            listener
        }
        Log.i(TAG, "alerts offered=${items.size} pending=${pending.size}")
        wake?.invoke()
    }

    fun pending(): List<InboxItem> = synchronized(lock) { displayRows() }

    /** Deduplicated open messages of one conversation, oldest first, for stacked previews. */
    fun stackedMessages(conversationKey: String): List<InboxItem> = synchronized(lock) {
        val target = InboxConversationNormalizer.normalizeCompositeKey(conversationKey)
        InboxAlertPolicy.deduplicatePreferRicher(saved + pending)
            .withIndex()
            .filter { InboxConversationNormalizer.matchKey(it.value.app, it.value.conversation) == target }
            .sortedWith(
                compareBy<IndexedValue<InboxItem>> {
                    InboxConversationGroups.captureMillis(it.value)
                }.thenBy { it.index },
            )
            .map { it.value }
    }

    private fun displayRows(): List<InboxItem> =
        InboxAlertPolicy.latestRows(saved + pending)
            .take(InboxAlertPolicy.MAX_ALERTS)

    /** A row was handled as a whole conversation; drop all of its rows. */
    fun removeConversation(conversationKey: String) {
        val target = InboxConversationNormalizer.normalizeCompositeKey(conversationKey)
        var changed = false
        var wake: (() -> Unit)? = null
        synchronized(lock) {
            val remaining = pending.filterNot {
                InboxConversationNormalizer.matchKey(it.app, it.conversation) == target
            }
            val remainingSaved = saved.filterNot {
                InboxConversationNormalizer.matchKey(it.app, it.conversation) == target
            }
            changed = remaining.size != pending.size || remainingSaved.size != saved.size
            if (changed) pending = remaining
            if (changed) saved = remainingSaved
            wake = listener
        }
        if (changed) wake?.invoke()
        Log.i(TAG, "alerts removed for a handled conversation")
    }

    fun clear() {
        synchronized(lock) {
            pending = emptyList()
        }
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
            val refreshed = InboxAlertPolicy.rank(pending.mapNotNull { old -> openById[old.id] })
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
