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
 * contributes only its newest item; the stack count comes from the server or
 * the local stacked messages.
 */
object InboxAlertPolicy {

    /** Rows the bubble keeps; older conversations fall back to Alertas. */
    const val MAX_ALERTS = 20

    fun qualifies(
        item: InboxItem,
        level: String,
        alreadyAnnounced: Set<String> = emptySet(),
        isSilenced: (InboxItem) -> Boolean = { false },
        isVip: (InboxItem) -> Boolean = { false },
    ): Boolean {
        if (item.id.isBlank() || item.id in alreadyAnnounced) return false
        val vip = isVip(item)
        if (!vip && isSilenced(item)) return false
        if (item.state != InboxItemState.OPEN) return false
        if (item.promotion || item.isSuperseded) return false
        // B5: a VIP app/person always alerts, whatever the bubble level says
        // and even while its analysis is still running.
        if (vip) return true
        if (item.status != InboxItemStatus.READY) return false
        val importance = effectiveImportance(item)
        return when (BubbleAlertLevel.normalize(level)) {
            BubbleAlertLevel.HIGH -> importance == InboxImportance.HIGH
            else -> importance == InboxImportance.HIGH ||
                importance == InboxImportance.MEDIUM ||
                (isChatMessage(item) && item.stackSuggestedReply.isNotBlank())
        }
    }

    /**
     * Newest item per conversation among the qualifiers, highest importance
     * then newest conversation first. This is what the listener offers to
     * [InboxAlertHost] once.
     *
     * [isSilenced] implements "silence but read" (polish round T1): a chat the
     * owner silenced inside IDUPI never pops, whatever the importance says.
     * [isVip] is the opposite rule (B5): VIP sources always pop.
     */
    fun select(
        items: List<InboxItem>,
        level: String,
        alreadyAnnounced: Set<String> = emptySet(),
        isSilenced: (InboxItem) -> Boolean = { false },
        isVip: (InboxItem) -> Boolean = { false },
    ): List<InboxItem> = items.asSequence()
        .filter { qualifies(it, level, alreadyAnnounced, isSilenced, isVip) }
        .groupBy { InboxConversationNormalizer.matchKey(it.app, it.conversation) }
        .values
        .mapNotNull { group -> group.maxByOrNull(InboxConversationGroups::newestMillis) }
        .let(::rank)
        .take(MAX_ALERTS)
        .toList()

    /** Chip body: "Ana · 3 mensajes: …" for chats, the summary for the rest. */
    fun chipText(item: InboxItem): String {
        val count = item.stackCount.coerceAtLeast(1)
        val summary = item.stackSummary.ifBlank { item.text }.trim()
        if (!isChatMessage(item)) return summary
        val name = if (item.isGroup) {
            InboxConversationNormalizer.cleanConversation(item.conversation)
                .ifBlank { InboxConversationNormalizer.cleanText(item.sender) }
        } else {
            InboxConversationNormalizer.cleanText(item.sender)
                .ifBlank { InboxConversationNormalizer.cleanConversation(item.conversation) }
        }
        if (name.isEmpty()) return summary
        val countLabel = if (count == 1) "1 mensaje" else "$count mensajes"
        return if (summary.isEmpty()) "$name · $countLabel" else "$name · $countLabel: $summary"
    }

    /** Renders one alert row; [hasReplyAction] gates the one-tap responder. */
    fun rowOf(
        item: InboxItem,
        hasReplyAction: Boolean,
        stackedMessages: List<InboxItem> = emptyList(),
    ): InboxAlertRow {
        val cleanConversation = InboxConversationNormalizer.cleanConversation(item.conversation)
        val cleanSender = InboxConversationNormalizer.cleanText(item.sender)
        val title = if (item.isGroup) {
            cleanConversation.ifBlank { cleanSender }
        } else {
            cleanSender.ifBlank { cleanConversation }
        }
        val effectiveCount = maxOf(item.stackCount.coerceAtLeast(1), stackedMessages.size)
        val summary = item.stackSummary.ifBlank {
            stackedPreview(stackedMessages, item.isGroup).ifBlank { item.text }
        }.trim()
        val reply = item.stackSuggestedReply
        return InboxAlertRow(
            id = item.id,
            kind = InboxAlertRowKind.ALERT,
            conversationKey = inboxConversationKey(item.app, cleanConversation.ifBlank { item.conversation }),
            app = item.app,
            appLabel = InboxApp.displayLabel(item.appLabel, item.app),
            title = title.ifBlank { "Alerta" },
            summary = summary,
            stackCount = effectiveCount,
            canRespond = reply.isNotBlank() && hasReplyAction,
            canOpen = true,
            canCopy = summary.isNotEmpty() || reply.isNotEmpty(),
            canPaste = false,
        )
    }

    /** Compact multi-line preview of stacked messages while agent analysis is pending. */
    internal fun stackedPreview(messages: List<InboxItem>, isGroup: Boolean): String {
        if (messages.size <= 1) return ""
        val recent = messages.takeLast(3)
        val distinctSenders = recent.map { InboxConversationNormalizer.cleanText(it.sender) }
            .filter { it.isNotEmpty() }
            .distinct()
        val showSender = isGroup || distinctSenders.size > 1
        return recent.mapNotNull { entry ->
            val body = entry.text.trim()
            if (body.isEmpty()) return@mapNotNull null
            val sender = InboxConversationNormalizer.cleanText(entry.sender)
            if (showSender && sender.isNotEmpty()) "$sender: $body" else body
        }.joinToString("\n")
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

    /** Fresh unanalyzed arrivals sit above LOW so they are never buried behind old low alerts. */
    internal fun importanceRank(item: InboxItem): Int = when (effectiveImportance(item)) {
        InboxImportance.HIGH -> 4
        InboxImportance.MEDIUM -> 3
        InboxImportance.LOW -> 1
        else -> if (item.status == InboxItemStatus.ANALYZING) 2 else 0
    }

    internal fun rank(items: Iterable<InboxItem>): List<InboxItem> =
        items.sortedWith(
            compareByDescending<InboxItem>(::importanceRank)
                .thenByDescending(InboxConversationGroups::newestMillis)
                .thenBy { it.id },
        )

    /**
     * Merges duplicate captures of the same message, preferring server-enriched
     * snapshots over raw local copies while keeping arrival order.
     */
    internal fun deduplicatePreferRicher(items: List<InboxItem>): List<InboxItem> {
        val merged = LinkedHashMap<String, InboxItem>()
        for (item in items) {
            val identity = item.noticeIdentity()
            val existing = merged[identity]
            merged[identity] = if (existing == null) item else preferRicher(existing, item)
        }
        return merged.values.toList()
    }

    internal fun preferRicher(first: InboxItem, second: InboxItem): InboxItem {
        val firstScore = richnessScore(first)
        val secondScore = richnessScore(second)
        return when {
            secondScore > firstScore -> second.copy(
                postedAt = first.postedAt ?: second.postedAt,
                stackCount = maxOf(first.stackCount, second.stackCount),
                isGroup = first.isGroup || second.isGroup,
            )
            firstScore > secondScore -> first.copy(
                postedAt = second.postedAt ?: first.postedAt,
                stackCount = maxOf(first.stackCount, second.stackCount),
                isGroup = first.isGroup || second.isGroup,
            )
            else -> second
        }
    }

    private fun richnessScore(item: InboxItem): Int {
        var score = 0
        if (!item.isLocalNotice()) score += 8
        if (item.status == InboxItemStatus.READY) score += 4
        if (item.stackSummary.isNotBlank()) score += 4
        if (item.stackSuggestedReply.isNotBlank()) score += 2
        if (effectiveImportance(item) != null) score += 2
        return score
    }

    /**
     * Collapses open captures into one stacked row per normalized conversation,
     * preserving the real stacked count and newest captured text.
     */
    internal fun latestRows(items: List<InboxItem>): List<InboxItem> {
        val unique = deduplicatePreferRicher(items)
        return rank(
            unique.withIndex().groupBy { InboxConversationNormalizer.matchKey(it.value.app, it.value.conversation) }
                .values.map { conversation ->
                    val ordered = conversation.sortedWith(
                        compareBy<IndexedValue<InboxItem>> {
                            InboxConversationGroups.captureMillis(it.value)
                        }.thenBy { it.index },
                    )
                    val newest = ordered.last().value
                    val stackedCount = maxOf(
                        ordered.size,
                        ordered.maxOf { it.value.stackCount.coerceAtLeast(1) },
                    )
                    val isGroup = ordered.any { it.value.isGroup }
                    val appLabel = newest.appLabel.ifBlank {
                        ordered.lastOrNull { it.value.appLabel.isNotBlank() }?.value?.appLabel.orEmpty()
                    }
                    val canonicalConversation = InboxConversationNormalizer.cleanConversation(newest.conversation)
                        .ifEmpty { newest.conversation }
                    newest.copy(
                        conversation = canonicalConversation,
                        appLabel = appLabel,
                        stackCount = stackedCount,
                        isGroup = isGroup,
                    )
                },
        )
    }
}
