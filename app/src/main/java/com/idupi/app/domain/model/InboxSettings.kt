package com.idupi.app.domain.model

/**
 * Phone-side Alertas settings (phone-inbox T2/T3).
 *
 * Defaults mirror the feature's agreed behaviour: the four original apps plus
 * Messenger and Telegram are followed, important unanswered items are reminded
 * every 15 minutes and auto-reply is OFF until the owner enables it. The
 * template is the only text an automatic reply ever sends (see the feature's
 * Decisions section); it is Spanish because the owner's contacts are.
 */
data class InboxSettings(
    /**
     * Apps IDUPI follows: a preset [InboxApp.id] or the package name of any
     * other installed app. Empty is a real choice ("follow nothing").
     */
    val followedApps: Set<String> = InboxApp.defaultFollowedIds,
    val reminderIntervalMinutes: Int = DEFAULT_REMINDER_INTERVAL_MINUTES,
    /** Only [InboxImportance.HIGH] or [InboxImportance.MEDIUM] trigger reminders. */
    val remindMinImportance: String = InboxImportance.HIGH,
    val autoReplyEnabled: Boolean = false,
    val autoReplyDelayMinutes: Int = DEFAULT_AUTO_REPLY_DELAY_MINUTES,
    val autoReplyTemplate: String = DEFAULT_AUTO_REPLY_TEMPLATE,
    /**
     * Conversations the owner silenced inside IDUPI (inbox-management T4),
     * keyed by `inboxConversationKey(app, conversation)`. IDUPI keeps capturing
     * them, removes their notification from the shade and suppresses their
     * reminders, so the owner can read a busy group without the notifications.
     * The source app's own mute must be OFF: a muted chat posts nothing.
     */
    val silencedConversations: Set<String> = emptySet(),
    /**
     * When each silenced conversation was added (epoch millis). Entries from
     * older builds without a timestamp read as 0 and render "desde antes";
     * the next write migrates them to that moment.
     */
    val silencedSince: Map<String, Long> = emptyMap(),
    /**
     * Apps (preset ids or package names) silenced inside IDUPI (B3). Their
     * captures are still read for the digest but never alert and leave the
     * shade while the filter switch is on.
     */
    val silencedApps: Set<String> = emptySet(),
    /**
     * Notification types silenced inside IDUPI (B3): one of
     * [com.idupi.app.data.inbox.InboxNotificationType]. A type rule applies to
     * every app and conversation unless a VIP rule wins.
     */
    val silencedTypes: Set<String> = emptySet(),
    /**
     * VIP apps and conversations (B5, "Importantes para mí"). A matching
     * capture always alerts and is never removed from the shade. VIP wins over
     * every silence rule; a classified promotion still never alerts.
     */
    val vipApps: Set<String> = emptySet(),
    val vipConversations: Set<String> = emptySet(),
    val vipTypes: Set<String> = emptySet(),
    /**
     * B1 owner switch "Ocultar de la barra lo que IDUPI filtra". Missing value
     * means ON: a filtered capture (silence rule, promotion, digest-only)
     * leaves the Android shade after IDUPI stores it.
     */
    val hideFilteredFromShade: Boolean = true,
    /**
     * Remove captured notifications from the phone shade (alerts-flow A1).
     * A capture leaves the shade only after the PC accepted the upload, so an
     * offline phone keeps it visible. Default ON: IDUPI's single silent
     * summary replaces the pile.
     */
    val clearCapturedFromShade: Boolean = true,
    /**
     * notification-flow T5: how loud the bubble is. [BubbleAlertLevel.HIGH]
     * only pings high alerts; [BubbleAlertLevel.MEDIUM_HIGH_MESSAGES] adds
     * medium alerts and chat messages with a ready suggested reply.
     */
    val bubbleAlertLevel: String = BubbleAlertLevel.MEDIUM_HIGH_MESSAGES,
    /**
     * notification-flow T7b "Avisos solo de IDUPI": the source apps' channels
     * are lowered to LOW through the shell helper and IDUPI posts its own
     * audible notice. OFF by default: it changes another app's settings and
     * needs the advanced phone access, so the owner opts in explicitly.
     */
    val quietAlertsEnabled: Boolean = false,
    /**
     * Phase 2 on-device offline AI: when the PC is unreachable and the phone
     * exposes AICore / Gemini Nano or LiteRT-LM on capable hardware, summarize
     * stacked alerts locally. Defaults ON and stays an inert no-op on handsets
     * without compatible hardware.
     */
    val onDeviceOfflineAiEnabled: Boolean = true,
    /** Selected LiteRT-LM model preset id (e.g. `qwen25_15b` quality vs `qwen3_06b` fast). */
    val onDeviceAiModelId: String = DEFAULT_ON_DEVICE_AI_MODEL_ID,
    /** Phase 3: mirror important incoming alerts as Android Auto voice-reply cards while driving. */
    val androidAutoAlertsEnabled: Boolean = true,
    /** Phase 3: show a quick "IDUPI Asistente" voice-reply card on Android Auto when connecting. */
    val androidAutoAssistantCardEnabled: Boolean = true,
    /**
     * R10d: audible notifications use IDUPI's water-drop sound. Missing value
     * means ON; the silent channel twin is used while it is off.
     */
    val waterDropNotificationsEnabled: Boolean = true,
) {

    companion object {
        const val DEFAULT_REMINDER_INTERVAL_MINUTES = 15
        const val DEFAULT_AUTO_REPLY_DELAY_MINUTES = 30
        const val DEFAULT_AUTO_REPLY_TEMPLATE =
            "Hola, en este momento no puedo responder. Te contesto apenas pueda."
        const val DEFAULT_ON_DEVICE_AI_MODEL_ID = "qwen25_15b"

        /** The only levels the reminder policy understands, lowest last. */
        val REMIND_MIN_IMPORTANCES = listOf(InboxImportance.HIGH, InboxImportance.MEDIUM)

        /**
         * Keeps an unknown stored level from silently disabling or flooding
         * reminders: anything outside the supported pair means "high", the
         * stricter choice.
         */
        fun normalizeImportance(raw: String?): String =
            if (raw in REMIND_MIN_IMPORTANCES) raw!! else InboxImportance.HIGH
    }
}

/**
 * notification-flow T5 "Avisos en la burbuja": how much the Navi bubble pings.
 * The default is the second, the owner's requested behaviour.
 */
object BubbleAlertLevel {
    /** Only high-importance alerts. */
    const val HIGH = "high"

    /** Medium and high alerts, plus chat messages with a ready suggested reply. */
    const val MEDIUM_HIGH_MESSAGES = "medium_high"

    val ALL = listOf(HIGH, MEDIUM_HIGH_MESSAGES)

    /** Unknown stored values fall back to the agreed default, never to "off". */
    fun normalize(raw: String?): String =
        if (raw in ALL) raw!! else MEDIUM_HIGH_MESSAGES
}
