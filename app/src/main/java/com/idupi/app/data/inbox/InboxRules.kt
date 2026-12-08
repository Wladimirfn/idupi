package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxSettings
import java.util.Locale

/** What a matching rule does to an alert (B3). */
enum class InboxRuleAction { SILENCE, VIP }

/** What a rule matches: an app, one conversation or a notification type. */
enum class InboxRuleScope { APP, CONVERSATION, TYPE }

/**
 * The notification types the owner can silence or mark important.
 *
 * The existing classifier exposes two content signals the phone can trust
 * without the PC: the promotion flag (server analysis or the deterministic
 * detector) and the MessagingStyle group flag. Everything else is OTHER.
 */
object InboxNotificationType {
    const val PROMOTION = "promotion"
    const val SOCIAL_GROUP = "social_group"
    const val OTHER = "other"

    val ALL = listOf(PROMOTION, SOCIAL_GROUP, OTHER)

    fun of(promotion: Boolean, isGroup: Boolean, isMail: Boolean): String = when {
        promotion -> PROMOTION
        isGroup && !isMail -> SOCIAL_GROUP
        else -> OTHER
    }

    fun normalize(raw: String?): String {
        val value = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return if (value in ALL) value else OTHER
    }

    /** Neutral Spanish label used by the rule UI. */
    fun label(raw: String?): String = when (normalize(raw)) {
        PROMOTION -> "Promociones"
        SOCIAL_GROUP -> "Grupos"
        else -> "Otros"
    }
}

/** One owner rule, as listed by the management screen. */
data class InboxRule(
    val scope: InboxRuleScope,
    val key: String,
    val action: InboxRuleAction,
)

/**
 * Immutable snapshot of the owner's silence and VIP rules, derived from
 * [InboxSettings] (B3/B5). The listener keeps one of these in a volatile field
 * so a notification callback never needs a suspend read.
 *
 * The legacy `silencedConversations` set is already a conversation SILENCE
 * rule set, so it needs no data migration: it is read as the conversation
 * scope of the same store. Legacy keys written by older builds keep matching
 * because both sides are normalized the same way.
 */
data class InboxRuleSet(
    val silencedApps: Set<String> = emptySet(),
    val silencedConversations: Set<String> = emptySet(),
    val silencedTypes: Set<String> = emptySet(),
    val vipApps: Set<String> = emptySet(),
    val vipConversations: Set<String> = emptySet(),
    val vipTypes: Set<String> = emptySet(),
) {

    /** Every rule, for the management screen. */
    fun rules(): List<InboxRule> = buildList {
        silencedApps.forEach { add(InboxRule(InboxRuleScope.APP, it, InboxRuleAction.SILENCE)) }
        silencedConversations.forEach {
            add(InboxRule(InboxRuleScope.CONVERSATION, it, InboxRuleAction.SILENCE))
        }
        silencedTypes.forEach { add(InboxRule(InboxRuleScope.TYPE, it, InboxRuleAction.SILENCE)) }
        vipApps.forEach { add(InboxRule(InboxRuleScope.APP, it, InboxRuleAction.VIP)) }
        vipConversations.forEach {
            add(InboxRule(InboxRuleScope.CONVERSATION, it, InboxRuleAction.VIP))
        }
        vipTypes.forEach { add(InboxRule(InboxRuleScope.TYPE, it, InboxRuleAction.VIP)) }
    }.sortedWith(
        compareBy<InboxRule> { it.action.ordinal }
            .thenBy { it.scope.ordinal }
            .thenBy { it.key.lowercase(Locale.ROOT) },
    )

    companion object {
        val EMPTY = InboxRuleSet()

        fun of(settings: InboxSettings): InboxRuleSet = InboxRuleSet(
            silencedApps = normalizedSet(settings.silencedApps),
            silencedConversations = normalizedSet(settings.silencedConversations) {
                InboxConversationNormalizer.normalizeCompositeKey(it)
            },
            silencedTypes = normalizedTypes(settings.silencedTypes),
            vipApps = normalizedSet(settings.vipApps),
            vipConversations = normalizedSet(settings.vipConversations) {
                InboxConversationNormalizer.normalizeCompositeKey(it)
            },
            vipTypes = normalizedTypes(settings.vipTypes),
        )

        private fun normalizedSet(
            values: Set<String>,
            normalize: (String) -> String = { InboxRulePolicy.normalizeApp(it) },
        ): Set<String> = values.mapNotNullTo(LinkedHashSet()) { raw ->
            normalize(raw).takeIf { it.isNotBlank() }
        }

        private fun normalizedTypes(values: Set<String>): Set<String> =
            values.mapTo(LinkedHashSet()) { InboxNotificationType.normalize(it) }
    }
}

/**
 * Pure rule matching (B3/B5).
 *
 * Precedence is explicit: a VIP rule always wins, then a conversation
 * silence, then an app silence, then a type silence. That is how a VIP person
 * stays loud inside an otherwise silenced app, and why silencing a type never
 * hides a marked conversation.
 */
object InboxRulePolicy {

    fun actionFor(
        rules: InboxRuleSet,
        app: String,
        packageName: String = "",
        conversation: String,
        type: String,
    ): InboxRuleAction? {
        val conversationKey = InboxConversationNormalizer.matchKey(app, conversation)
        if (rules.vipApps.any { matchesApp(it, app, packageName) }) return InboxRuleAction.VIP
        if (rules.vipConversations.any {
                InboxConversationNormalizer.normalizeCompositeKey(it) == conversationKey
            }
        ) {
            return InboxRuleAction.VIP
        }
        val typeKey = InboxNotificationType.normalize(type)
        if (rules.vipTypes.any { InboxNotificationType.normalize(it) == typeKey }) {
            return InboxRuleAction.VIP
        }
        if (rules.silencedConversations.any {
                InboxConversationNormalizer.normalizeCompositeKey(it) == conversationKey
            }
        ) {
            return InboxRuleAction.SILENCE
        }
        if (rules.silencedApps.any { matchesApp(it, app, packageName) }) return InboxRuleAction.SILENCE
        if (rules.silencedTypes.any { InboxNotificationType.normalize(it) == typeKey }) {
            return InboxRuleAction.SILENCE
        }
        return null
    }

    fun isSilenced(
        rules: InboxRuleSet,
        app: String,
        packageName: String = "",
        conversation: String,
        type: String,
    ): Boolean = actionFor(rules, app, packageName, conversation, type) == InboxRuleAction.SILENCE

    fun isVip(
        rules: InboxRuleSet,
        app: String,
        packageName: String = "",
        conversation: String,
        type: String,
    ): Boolean = actionFor(rules, app, packageName, conversation, type) == InboxRuleAction.VIP

    /** Type of an inbox item, using the same two signals the capture has. */
    fun typeOf(app: String, packageName: String, conversation: String, isGroup: Boolean, promotion: Boolean): String {
        val mail = InboxApp.fromId(app)?.isMail == true ||
            InboxApp.fromPackageName(packageName)?.isMail == true
        return InboxNotificationType.of(promotion, isGroup, mail)
    }

    fun normalizeApp(raw: String?): String = raw?.trim()?.lowercase(Locale.ROOT).orEmpty()

    private fun matchesApp(rule: String, app: String, packageName: String): Boolean {
        val normalizedRule = normalizeApp(rule)
        if (normalizedRule.isEmpty()) return false
        return normalizedRule == normalizeApp(app) ||
            (packageName.isNotBlank() && normalizedRule == normalizeApp(packageName))
    }
}
