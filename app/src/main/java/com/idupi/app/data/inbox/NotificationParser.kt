package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxApp
import java.time.Instant
import java.util.Locale

/** One MessagingStyle entry, reduced to the fields capture cares about. */
data class MessagingLine(
    val sender: String?,
    val text: String?,
    /**
     * notification-flow T10: the line's Person is the MessagingStyle user, so
     * this is the owner's own message and never an alert.
     */
    val isFromUser: Boolean = false
)

/**
 * Everything [NotificationParser] needs from a `StatusBarNotification`, as
 * plain values. Keeping the input this small is what lets the capture rules be
 * unit-tested on the JVM without Robolectric: the listener is the only place
 * that touches the Android notification objects.
 */
data class NotificationSnapshot(
    val packageName: String,
    val key: String,
    val postTime: Long,
    val isOngoing: Boolean = false,
    /** `FLAG_FOREGROUND_SERVICE`: the notification belongs to a running service. */
    val isForegroundService: Boolean = false,
    val isGroupSummary: Boolean = false,
    /** `Notification.getCategory()`, e.g. "msg", "call", "progress". */
    val category: String? = null,
    val title: String? = null,
    val text: String? = null,
    val bigText: String? = null,
    /** Group name from MessagingStyle (or EXTRA_CONVERSATION_TITLE). */
    val conversationTitle: String? = null,
    /**
     * notification-flow T10: the MessagingStyle user (the owner) name. Lines
     * whose sender matches it are the owner's own lines.
     */
    val selfName: String? = null,
    /**
     * notification-flow T1: `MessagingStyle.isGroupConversation()`. False when
     * the notification has no MessagingStyle; mail is never a group.
     */
    val isGroup: Boolean = false,
    val messagingLines: List<MessagingLine> = emptyList()
)

/**
 * A notification that should become an inbox item.
 *
 * [app] is the wire app id: a preset [InboxApp.id] or the package name of any
 * other followed app (see [InboxApp.appIdFor]); [postedAt] is ISO-8601 because
 * that is what `POST /api/v1/inbox/messages` accepts. [appLabel] is filled by
 * the listener, which owns the PackageManager lookup, so the parser stays pure.
 */
data class CapturedMessage(
    val app: String,
    val packageName: String,
    val sender: String,
    val conversation: String,
    val text: String,
    val postedAt: String,
    val notificationKey: String,
    val appLabel: String = "",
    /**
     * inbox-management T4: the conversation is silenced inside IDUPI, so the
     * upload asks the server to skip the per-message agent and keep the item
     * for the conversation digest.
     */
    val digestOnly: Boolean = false,
    /**
     * notification-flow T1: MessagingStyle marked this notification as a group
     * conversation. Always false for mail.
     */
    val isGroup: Boolean = false,
    /**
     * notification-flow T10: the newest MessagingStyle line came from the
     * style's user (the owner). Uploaded as a style sample, never an alert.
     */
    val fromOwner: Boolean = false,
    /**
     * B4: the deterministic detector classified this capture as a promotion
     * (commercial urgency from an app/business). Promotions never alert and
     * survive only in the Promociones area.
     */
    val promotion: Boolean = false
)

/**
 * Pure capture rules (phone-inbox T2/T3): which notifications become inbox
 * items and what each field means for messaging vs mail.
 *
 * Skipped on purpose:
 * - any package whose follow key is not in the owner's followed set, including
 *   our own package;
 * - ongoing notifications (calls, music, navigation): they are not messages;
 * - group summaries, which only repeat messages already captured;
 * - call, progress, transport, service and system categories, which are never
 *   a conversation the owner can answer;
 * - blank text;
 * - messaging aggregation rows ("3 mensajes nuevos" / "3 new messages"),
 *   which are summaries of a summary and carry no sender.
 */
object NotificationParser {

    /** Our own package is never followed; kept explicit so it can never leak in. */
    const val OWN_PACKAGE = "com.idupi.app"

    /**
     * Categories that never describe a message. These mirror the string values
     * of `android.app.Notification.CATEGORY_*` so this file stays Android-free.
     */
    private val SKIPPED_CATEGORIES = setOf("call", "progress", "transport", "service", "system")

    /** A messaging app's Android 13+ aggregation row, in the phone's language. */
    private val MESSAGING_SUMMARY = Regex(
        "^\\s*\\d+\\s+(mensajes nuevos|new messages)(\\s+de\\s+.*)?\\s*$",
        RegexOption.IGNORE_CASE
    )

    /** Common localized labels apps use for the owner inside MessagingStyle. */
    private val SELF_SENDER_LABELS = setOf("tú", "tu", "you", "yo", "me", "mí")

    /**
     * @param followedApps preset ids or package names the owner follows.
     */
    fun parse(
        snapshot: NotificationSnapshot,
        followedApps: Set<String>,
        ownPackageName: String = OWN_PACKAGE
    ): CapturedMessage? {
        val (appId, conversation) =
            conversationOf(snapshot, followedApps, ownPackageName) ?: return null
        val postedAt = Instant.ofEpochMilli(snapshot.postTime).toString()
        val preset = InboxApp.fromPackageName(snapshot.packageName)
        return if (preset?.isMail == true) {
            mail(snapshot, appId, conversation, postedAt)
        } else {
            messaging(snapshot, appId, conversation, postedAt)
        }
    }

    /**
     * The conversation a notification belongs to, even when [parse] will not
     * upload it (blank text, aggregation row, already-captured key). The
     * content-intent cache uses this to keep a child notification's intent for
     * a captured conversation without ever taking a group summary.
     *
     * Null means "not a conversation notification": own package, ongoing,
     * group summary, skipped category, unfollowed app, an aggregation row or a
     * notification with no conversation/title at all.
     */
    fun conversationOf(
        snapshot: NotificationSnapshot,
        followedApps: Set<String>,
        ownPackageName: String = OWN_PACKAGE
    ): Pair<String, String>? {
        if (snapshot.packageName == ownPackageName) return null
        if (snapshot.isOngoing) return null
        if (snapshot.isGroupSummary) return null
        if (snapshot.category != null && snapshot.category in SKIPPED_CATEGORIES) return null

        val appId = InboxApp.appIdFor(snapshot.packageName)
        if (appId !in followedApps && snapshot.packageName !in followedApps) return null

        val preset = InboxApp.fromPackageName(snapshot.packageName)
        val conversation = if (preset?.isMail == true) {
            InboxConversationNormalizer.cleanConversation(snapshot.conversationTitle)
                .takeUnless { it.isEmpty() || InboxConversationNormalizer.isAggregationTitle(it) }
                ?: InboxConversationNormalizer.cleanConversation(snapshot.title)
        } else {
            val lastLine = snapshot.messagingLines.lastOrNull { !it.text.isNullOrBlank() }
            val text = (lastLine?.text ?: snapshot.bigText ?: snapshot.text)
                ?.trim().orEmpty()
            // An aggregation row ("3 mensajes nuevos") is a summary of a
            // summary, never a child conversation to open.
            if (MESSAGING_SUMMARY.matches(text) || InboxConversationNormalizer.isAggregationTitle(text)) return null
            val rawGroupName = InboxConversationNormalizer.cleanConversation(snapshot.conversationTitle)
            val groupName = if (InboxConversationNormalizer.isAggregationTitle(rawGroupName)) "" else rawGroupName
            val rawTitle = InboxConversationNormalizer.cleanConversation(snapshot.title)
            val title = if (InboxConversationNormalizer.isAggregationTitle(rawTitle)) "" else rawTitle
            val lastIsSelf = lastLine != null && isSelfLine(lastLine, snapshot)
            // T10: the owner's own line must keep the real chat: the group
            // name, the other participant or the notification title — never
            // the "Tú"/"You" sender.
            val otherSender = snapshot.messagingLines
                .lastOrNull { !it.text.isNullOrBlank() && !isSelfLine(it, snapshot) }
                ?.sender
                ?.let(InboxConversationNormalizer::cleanConversation)
                ?.takeIf { it.isNotEmpty() && !InboxConversationNormalizer.isAggregationTitle(it) }
            val lastSender = InboxConversationNormalizer.cleanConversation(lastLine?.sender)
                .takeIf { it.isNotEmpty() && !InboxConversationNormalizer.isAggregationTitle(it) }
            val strippedGroupTitle = if (snapshot.isGroup && groupName.isEmpty() && title.isNotEmpty() && lastSender != null) {
                val suffix = ": $lastSender"
                if (title.endsWith(suffix, ignoreCase = true) && title.length > suffix.length) {
                    title.dropLast(suffix.length).trim()
                } else {
                    ""
                }
            } else {
                ""
            }
            when {
                groupName.isNotEmpty() -> groupName
                strippedGroupTitle.isNotEmpty() -> strippedGroupTitle
                lastIsSelf -> otherSender ?: title
                else -> lastSender ?: title
            }
        }
        if (conversation.isEmpty()) return null
        // T10: a self line whose only "conversation" is the owner label has no
        // real chat to learn from; skip it instead of storing a "Tú" sample.
        if (isSelfConversation(conversation, snapshot)) return null
        return appId to conversation
    }

    private fun isSelfConversation(conversation: String, snapshot: NotificationSnapshot): Boolean {
        val normalized = conversation.trim()
        if (normalized.lowercase(Locale.ROOT) in SELF_SENDER_LABELS) return true
        val selfName = snapshot.selfName?.trim().orEmpty()
        return selfName.isNotEmpty() && normalized.equals(selfName, ignoreCase = true)
    }

    /** T10: the style's user, its name or the common self labels. */
    private fun isSelfLine(line: MessagingLine, snapshot: NotificationSnapshot): Boolean {
        if (line.isFromUser) return true
        val sender = line.sender?.trim().orEmpty()
        if (sender.isEmpty()) return false
        val selfName = snapshot.selfName?.trim().orEmpty()
        if (selfName.isNotEmpty() && sender.equals(selfName, ignoreCase = true)) return true
        return sender.lowercase(Locale.ROOT) in SELF_SENDER_LABELS
    }

    /**
     * Messaging (WhatsApp, Messenger, Telegram, and any other followed app):
     * prefer the last MessagingStyle message, because a conversation
     * notification repeats the recent ones and only the newest matters.
     * Without a MessagingStyle the notification text is the message and the
     * title is the contact (1:1) or the group (group chat).
     */
    private fun messaging(
        snapshot: NotificationSnapshot,
        appId: String,
        conversation: String,
        postedAt: String
    ): CapturedMessage? {
        val lastLine = snapshot.messagingLines.lastOrNull { !it.text.isNullOrBlank() }
        val text = (
            lastLine?.text
                ?: snapshot.bigText
                ?: snapshot.text
            )?.trim().orEmpty()
        if (text.isEmpty()) return null
        if (MESSAGING_SUMMARY.matches(text) || InboxConversationNormalizer.isAggregationTitle(text)) return null

        val sender = InboxConversationNormalizer.cleanText(lastLine?.sender)
            .takeIf { it.isNotEmpty() }
            ?: InboxConversationNormalizer.cleanConversation(snapshot.title)
                .takeUnless(InboxConversationNormalizer::isAggregationTitle)
                .orEmpty()
        val fromOwner = lastLine != null && isSelfLine(lastLine, snapshot)

        return CapturedMessage(
            app = appId,
            packageName = snapshot.packageName,
            sender = sender,
            conversation = conversation,
            text = text,
            postedAt = postedAt,
            notificationKey = snapshot.key,
            isGroup = snapshot.isGroup,
            fromOwner = fromOwner
        )
    }

    /**
     * Mail: the title is the sender, `bigText` is subject + snippet and is the
     * text the agent must analyze. Gmail sets a group summary for threaded
     * mail, so those are already filtered above. Mail is never a group chat.
     */
    private fun mail(
        snapshot: NotificationSnapshot,
        appId: String,
        conversation: String,
        postedAt: String
    ): CapturedMessage? {
        val sender = InboxConversationNormalizer.cleanText(snapshot.title)
        val text = (snapshot.bigText ?: snapshot.text)?.trim().orEmpty()
        if (text.isEmpty()) return null

        return CapturedMessage(
            app = appId,
            packageName = snapshot.packageName,
            sender = sender,
            conversation = conversation,
            text = text,
            postedAt = postedAt,
            notificationKey = snapshot.key
        )
    }
}

