package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxDigest
import com.idupi.app.domain.model.InboxItem
import java.time.Instant

/**
 * Open items of one chat, ready for the Alertas list (`inbox-management` T4).
 *
 * A conversation with one open item renders as the usual card; two or more
 * render as one conversation card with a digest. Keeping this grouping pure
 * makes the ordering rules testable without Compose.
 */
data class InboxConversationGroup(
    val conversationKey: String,
    val app: String,
    /** PackageManager label captured by the phone; newest non-blank one wins. */
    val appLabel: String,
    val conversation: String,
    /** Newest first, matching the server list order. */
    val items: List<InboxItem>,
    val newestAtMillis: Long
) {
    val count: Int get() = items.size

    /** The item whose suggested reply/actions a single-item card uses. */
    val newestItem: InboxItem get() = items.first()

    /** notification-flow T2: the chat is a group, so it gets "Resumir ahora". */
    val isGroup: Boolean get() = items.any { it.isGroup }

    /** Digest summary when it exists; the newest item's stack summary otherwise. */
    fun summary(digest: InboxDigest?): String =
        digest?.summary?.trim()?.takeIf { it.isNotEmpty() } ?: newestItem.stackSummary

    /** Digest reply when it exists; the newest item's stack reply otherwise. */
    fun suggestedReply(digest: InboxDigest?): String =
        digest?.suggestedReply?.trim()?.takeIf { it.isNotEmpty() }
            ?: newestItem.stackSuggestedReply
}

/** Pure grouping and ordering for the Alertas conversation cards. */
object InboxConversationGroups {

    /**
     * Key of the single card that holds every open promotion (alerts-flow A2).
     * It contains no separator, so it can never collide with a real
     * `app|conversation` key.
     */
    const val PROMOTIONS_KEY = "promotions"

    /**
     * Key of the single card that holds every rule-silenced notification
     * (B2/B3). Like [PROMOTIONS_KEY], it cannot collide with a real
     * `app|conversation` key.
     */
    const val SUMMARIES_KEY = "summaries"

    /**
     * Groups open items by normalized `app|conversation`, highest importance
     * then newest conversation first. Items with no parseable timestamp sort
     * last (oldest), so a malformed date never hides a real message behind it.
     *
     * Promotions are pulled out of their conversations into one extra group
     * that always comes last (alerts-flow A2): marketing never renders as an
     * individual pending card, whatever app or chat it came from. Items the
     * owner's silence rules hide (B3) form one "Resúmenes" group before it, so
     * the pending list only shows what passed the filter.
     */
    fun group(
        items: List<InboxItem>,
        isHidden: (InboxItem) -> Boolean = { false },
    ): List<InboxConversationGroup> {
        val promotions = promotionItems(items)
        val nonPromotions = items.filterNot { it.promotion }
        val summaries = nonPromotions.filter(isHidden).sortedByDescending(::newestMillis)
        val regular = nonPromotions.filterNot(isHidden)
        val byKey = LinkedHashMap<String, MutableList<InboxItem>>()
        for (item in regular) {
            val key = InboxConversationNormalizer.matchKey(item.app, item.conversation)
            byKey.getOrPut(key) { mutableListOf() }.add(item)
        }

        val groups = byKey
            .values
            .map { grouped ->
                val ordered = grouped.sortedByDescending(::newestMillis)
                val label = ordered.firstOrNull { it.appLabel.isNotBlank() }?.appLabel.orEmpty()
                val canonicalConversation = InboxConversationNormalizer.cleanConversation(ordered.first().conversation)
                    .ifEmpty { ordered.first().conversation }
                InboxConversationGroup(
                    conversationKey = inboxConversationKey(ordered.first().app, canonicalConversation),
                    app = ordered.first().app,
                    appLabel = label,
                    conversation = canonicalConversation,
                    items = ordered,
                    newestAtMillis = newestMillis(ordered.first())
                )
            }
            .sortedWith(
                compareByDescending<InboxConversationGroup> {
                    it.items.maxOf(InboxAlertPolicy::importanceRank)
                }.thenByDescending { it.newestAtMillis }
                    .thenBy { it.conversationKey }
            )

        val result = groups.toMutableList()
        if (summaries.isNotEmpty()) {
            result += InboxConversationGroup(
                conversationKey = SUMMARIES_KEY,
                app = "",
                appLabel = "",
                conversation = "Resúmenes",
                items = summaries,
                newestAtMillis = newestMillis(summaries.first()),
            )
        }
        if (promotions.isNotEmpty()) {
            result += InboxConversationGroup(
                conversationKey = PROMOTIONS_KEY,
                app = "",
                appLabel = "",
                conversation = "Promociones",
                items = promotions,
                newestAtMillis = newestMillis(promotions.first()),
            )
        }
        return result
    }

    /** Promotion items of every app, newest first; the screen shows them all. */
    fun promotionItems(items: List<InboxItem>): List<InboxItem> =
        items.filter { it.promotion }.sortedByDescending(::newestMillis)

    /** `receivedAt` wins over `postedAt`; 0 when neither parses. */
    fun newestMillis(item: InboxItem): Long =
        parseInstantMillis(item.receivedAt)
            ?: parseInstantMillis(item.postedAt)
            ?: 0L

    internal fun captureMillis(item: InboxItem): Long =
        parseInstantMillis(item.postedAt) ?: newestMillis(item)

    private fun parseInstantMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
    }
}
