package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState

/**
 * One phone notification for a whole conversation (notification-flow T2).
 *
 * The notification id is derived only from the conversation key, so every
 * reminder, important-ready ping and ready-reply update replaces the previous
 * one instead of stacking one notification per item. Lines are ordered oldest
 * to newest, the title carries the count and the body is the stack summary
 * (the conversation digest when the server attached one).
 */
data class InboxStackNotification(
    val conversationKey: String,
    val notificationId: Int,
    val title: String,
    val text: String,
    val lines: List<String>,
    val count: Int,
    val isGroup: Boolean,
    val app: String,
    val conversation: String,
    val appLabel: String,
    val suggestedReply: String,
)

/** Pure stack building rules; the notifier only renders the result. */
object InboxNotificationStack {

    /** Lines the InboxStyle keeps; the title count carries the rest. */
    const val MAX_LINES = 5

    /** Longest inline message line kept in the shade. */
    const val MAX_LINE_CHARS = 120

    /** Longest stack summary kept as the notification body. */
    const val MAX_TEXT_CHARS = 180

    /**
     * Stable notification id per conversation: the same key always updates the
     * same notification, whatever trigger posted it.
     */
    fun notificationId(conversationKey: String): Int =
        ("inbox_stack:$conversationKey").hashCode() and 0x7FFFFFFF

    /**
     * Open, non-promotion items grouped by `app|conversation`. Promotions never
     * buzz and closed items already left the stack.
     */
    fun byConversation(items: List<InboxItem>): Map<String, List<InboxItem>> =
        items.asSequence()
            .filter(::isStackable)
            .groupBy { inboxConversationKey(it.app, it.conversation) }

    /** Builds the notification model for one conversation, or null when empty. */
    fun build(items: List<InboxItem>): InboxStackNotification? {
        val open = items.filter(::isStackable)
        if (open.isEmpty()) return null
        val newest = open.maxByOrNull(InboxConversationGroups::newestMillis) ?: return null
        val key = inboxConversationKey(newest.app, newest.conversation)
        val sameConversation = open
            .filter { inboxConversationKey(it.app, it.conversation) == key }
            .sortedBy(InboxConversationGroups::newestMillis)
        val count = maxOf(sameConversation.size, newest.stackCount.coerceAtLeast(1))
        val name = newest.conversation.trim()
            .ifEmpty { newest.sender.trim() }
            .ifEmpty { InboxApp.displayLabel(newest.appLabel, newest.app) }
            .ifEmpty { "Mensajes" }
        val title = if (count == 1) {
            "$name · 1 mensaje"
        } else {
            "$name · $count mensajes"
        }
        return InboxStackNotification(
            conversationKey = key,
            notificationId = notificationId(key),
            title = title,
            text = clip(newest.stackSummary.ifEmpty { newest.text }, MAX_TEXT_CHARS),
            lines = sameConversation.takeLast(MAX_LINES).map(::line),
            count = count,
            isGroup = sameConversation.any { it.isGroup },
            app = newest.app,
            conversation = newest.conversation,
            appLabel = InboxApp.displayLabel(newest.appLabel, newest.app),
            suggestedReply = newest.stackSuggestedReply,
        )
    }

    /**
     * One shade line: `sender: message`. The line uses the item's own summary
     * or text, never the conversation digest, so the stack reads as messages.
     */
    fun line(item: InboxItem): String {
        val body = item.summary.trim().ifEmpty { item.text.trim() }
        val sender = item.sender.trim()
        val raw = if (sender.isEmpty()) body else "$sender: $body"
        return clip(raw, MAX_LINE_CHARS)
    }

    private fun isStackable(item: InboxItem): Boolean =
        item.id.isNotBlank() &&
            item.state == InboxItemState.OPEN &&
            !item.promotion &&
            item.conversation.isNotBlank()

    private fun clip(value: String, maxChars: Int): String {
        val trimmed = value.trim()
        if (trimmed.length <= maxChars) return trimmed
        return trimmed.take(maxChars - 1).trimEnd() + "…"
    }
}
