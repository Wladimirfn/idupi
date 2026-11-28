package com.idupi.app.data.inbox

import com.idupi.app.domain.model.BubbleAlertLevel
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.InboxItemStatus

/** Which surface a bubble row came from. */
enum class InboxAlertRowKind { ALERT, SUGGESTION }

/**
 * One row of the Navi card. Pure state: the overlay only renders it and wires
 * the click handlers.
 */
data class InboxAlertRow(
    val id: String,
    val kind: InboxAlertRowKind,
    val conversationKey: String,
    val app: String,
    val appLabel: String,
    val title: String,
    val summary: String,
    val stackCount: Int,
    val canRespond: Boolean,
    val canOpen: Boolean,
    val canCopy: Boolean,
    val canPaste: Boolean,
)

/**
 * Selection rules for the Navi bubble (notification-flow T3).
 *
 * A row qualifies when it is a freshly ready, open, non-promotion item at the
 * owner's chosen level, or (in the default level) a chat message with a ready
 * suggested reply. Superseded stack members are skipped and a conversation
 * contributes only its newest item; the stack count comes from the server.
 */
object InboxAlertPolicy {

    /** Rows the bubble keeps; older conversations fall back to Alertas. */
    const val MAX_ALERTS = 20

    fun qualifies(
        item: InboxItem,
        level: String,
        alreadyAnnounced: Set<String> = emptySet(),
        isSilenced: (String) -> Boolean = { false },
    ): Boolean {
        if (item.id.isBlank() || item.id in alreadyAnnounced) return false
        if (isSilenced(inboxConversationKey(item.app, item.conversation))) return false
        if (item.state != InboxItemState.OPEN) return false
        if (item.status != InboxItemStatus.READY) return false
        if (item.promotion || item.isSuperseded) return false
        val importance = effectiveImportance(item)
        return when (BubbleAlertLevel.normalize(level)) {
            BubbleAlertLevel.HIGH -> importance == InboxImportance.HIGH
            else -> importance == InboxImportance.HIGH ||
                importance == InboxImportance.MEDIUM ||
                (isChatMessage(item) && item.stackSuggestedReply.isNotBlank())
        }
    }

    /**
     * Newest item per conversation among the qualifiers, newest conversation
     * first. This is what the listener offers to [InboxAlertHost] once.
     *
     * [isSilenced] implements "silence but read" (polish round T1): a chat the
     * owner silenced inside IDUPI never pops, whatever the importance says.
     */
    fun select(
        items: List<InboxItem>,
        level: String,
        alreadyAnnounced: Set<String> = emptySet(),
        isSilenced: (String) -> Boolean = { false },
    ): List<InboxItem> = items.asSequence()
        .filter { qualifies(it, level, alreadyAnnounced, isSilenced) }
        .groupBy { inboxConversationKey(it.app, it.conversation) }
        .values
        .mapNotNull { group -> group.maxByOrNull(InboxConversationGroups::newestMillis) }
        .sortedByDescending(InboxConversationGroups::newestMillis)
        .take(MAX_ALERTS)
        .toList()

    /** Chip body: "Ana · 3 mensajes: …" for chats, the summary for the rest. */
    fun chipText(item: InboxItem): String {
        val count = item.stackCount.coerceAtLeast(1)
        val summary = item.stackSummary.ifBlank { item.text }.trim()
        if (!isChatMessage(item)) return summary
        val name = item.sender.trim().ifBlank { item.conversation.trim() }
        if (name.isEmpty()) return summary
        val countLabel = if (count == 1) "1 mensaje" else "$count mensajes"
        return if (summary.isEmpty()) "$name · $countLabel" else "$name · $countLabel: $summary"
    }

    /** Renders one alert row; [hasReplyAction] gates the one-tap responder. */
    fun rowOf(item: InboxItem, hasReplyAction: Boolean): InboxAlertRow {
        val title = if (item.isGroup) {
            item.conversation.trim().ifBlank { item.sender.trim() }
        } else {
            item.sender.trim().ifBlank { item.conversation.trim() }
        }
        val summary = item.stackSummary.ifBlank { item.text }.trim()
        val reply = item.stackSuggestedReply
        return InboxAlertRow(
            id = item.id,
            kind = InboxAlertRowKind.ALERT,
            conversationKey = inboxConversationKey(item.app, item.conversation),
            app = item.app,
            appLabel = InboxApp.displayLabel(item.appLabel, item.app),
            title = title.ifBlank { "Alerta" },
            summary = summary,
            stackCount = item.stackCount.coerceAtLeast(1),
            canRespond = reply.isNotBlank() && hasReplyAction,
            canOpen = true,
            canCopy = summary.isNotEmpty() || reply.isNotEmpty(),
            canPaste = false,
        )
    }

    /** The F1 "Abrir" suggestion rendered as one more row of the same card. */
    fun suggestionRow(text: String, packageName: String = ""): InboxAlertRow {
        val suggestion = text.trim()
        val preset = InboxApp.fromPackageName(packageName)
        return InboxAlertRow(
            id = "suggestion",
            kind = InboxAlertRowKind.SUGGESTION,
            conversationKey = "",
            app = preset?.id.orEmpty(),
            appLabel = preset?.label.orEmpty(),
            title = "Sugerencia",
            summary = suggestion,
            stackCount = 1,
            canRespond = false,
            canOpen = false,
            canCopy = suggestion.isNotEmpty(),
            canPaste = suggestion.isNotEmpty(),
        )
    }

    /** The badge number: every pending alert plus the F1 suggestion. */
    fun badgeCount(alerts: List<InboxAlertRow>, suggestion: Boolean): Int =
        alerts.size + if (suggestion) 1 else 0

    fun isChatMessage(item: InboxItem): Boolean {
        val app = InboxApp.fromId(item.app) ?: InboxApp.fromPackageName(item.packageName)
        return app?.isMail != true
    }

    fun effectiveImportance(item: InboxItem): String? =
        item.stackImportance ?: item.importance
}
