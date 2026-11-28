package com.idupi.app.data.inbox

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.idupi.app.MainActivity
import com.idupi.app.data.inbox.quiet.QuietNoticePolicy
import com.idupi.app.data.inbox.quiet.QuietNoticeRegistry
import com.idupi.app.data.notification.SupervisorNotificationManager
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxItem

/**
 * Local notifications for the inbox (phone-inbox T4, notification-flow T2).
 *
 * A conversation has ONE notification, updated in place: reminders, the
 * important-ready ping and the ready-reply ping all reuse the id derived from
 * the conversation key, show the stacked messages (oldest first, newest last),
 * carry the message count in the title and use the stack summary as the body.
 *
 * Actions:
 * - "Responder" sends the stack's suggested reply through the live quick-reply
 *   action and closes the conversation on the server (same path as
 *   `sendGroupSuggestion`).
 * - "Resumir ahora" (groups) asks the server for the conversation digest.
 *
 * The silent capture summary is separate and unchanged. Message text is shown
 * to the owner, never logged here.
 */
class InboxNotifier(private val context: Context) {

    private val notifications = NotificationManagerCompat.from(context)

    init {
        createChannels()
    }

    /** Updates the conversation notification with the stack's reminder. */
    fun showReminder(items: List<InboxItem>) {
        InboxNotificationStack.build(items)?.let { stack ->
            postStack(stack, REMINDER_CHANNEL_ID)
        }
    }

    /** Updates the conversation notification when its analysis turns important. */
    fun showImportantReady(items: List<InboxItem>) {
        InboxNotificationStack.build(items)?.let { stack ->
            postStack(stack, SupervisorNotificationManager.CHANNEL_ID)
        }
    }

    /**
     * Updates the conversation notification when a high-importance stack has a
     * ready reply. The tap still opens Alertas where the owner reviews it.
     */
    fun showReadyReply(items: List<InboxItem>) {
        InboxNotificationStack.build(items)?.let { stack ->
            postStack(stack, SupervisorNotificationManager.CHANNEL_ID)
        }
    }

    /**
     * alerts-flow A3: the Interactuar investigation finished. The body is the
     * owner's own instruction, never the alert text or the answer, and the tap
     * opens Alertas where the answer is shown in full.
     */
    fun showAgentAnswer(item: InboxItem) {
        val instruction = item.interaction?.instruction.orEmpty()
        post(
            notificationId = notificationId(ANSWER_TAG, item.id),
            channelId = SupervisorNotificationManager.CHANNEL_ID,
            title = InboxAgentAnswer.TITLE,
            text = InboxAgentAnswer.notificationText(instruction),
            appLabel = InboxApp.displayLabel(item.appLabel, item.app)
        )
    }

    /**
     * alert-actions follow-up: the phone agent finished an alert interaction
     * and the bubble could not show it (bubble disabled or accessibility not
     * connected). The body is the final answer, or the short failure, so the
     * owner still reads the result; the tap opens Alertas.
     */
    fun showAlertAnswer(item: InboxItem) {
        val interaction = item.interaction ?: return
        val text = interaction.answer.trim()
            .ifEmpty { interaction.error?.trim().orEmpty() }
            .ifEmpty { "El agente no devolvió una respuesta." }
        post(
            notificationId = notificationId(ANSWER_TAG, item.id),
            channelId = SupervisorNotificationManager.CHANNEL_ID,
            title = InboxAgentAnswer.TITLE,
            text = text,
            appLabel = InboxApp.displayLabel(item.appLabel, item.app)
        )
    }

    /** Drops a conversation's notification once the whole stack is answered. */
    fun cancelConversation(conversationKey: String) {
        runCatching {
            notifications.cancel(InboxNotificationStack.notificationId(conversationKey))
        }
    }

    /**
     * notification-flow T7b "Avisos solo de IDUPI": the source app is silenced
     * at its channel, so IDUPI posts the audible notice. It shares the
     * conversation notification id with [postStack], so the processed alert
     * that arrives later replaces it in place (no second sound) and the
     * existing closure paths cancel it. Each new quiet message alerts again.
     */
    fun showQuietCapture(captured: CapturedMessage, contentIntent: PendingIntent?) {
        val notice = QuietNoticePolicy.build(captured)
        ensureQuietChannel()
        val mail = InboxApp.fromPackageName(captured.packageName)?.isMail == true
        val builder = NotificationCompat.Builder(context, QUIET_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(notice.title)
            .setContentText(notice.text)
            .setSubText(notice.appLabel)
            .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(
                if (mail) NotificationCompat.CATEGORY_EMAIL
                else NotificationCompat.CATEGORY_MESSAGE
            )
            // A new quiet message must buzz every time. The processed alert
            // posted later through postStack() uses onlyAlertOnce, so it
            // updates silently.
            .setOnlyAlertOnce(false)
            .setAutoCancel(true)
            .addExtras(quietExtras(captured.app, captured.conversation))
            .setContentIntent(contentIntent ?: openAlertsIntent(notice.notificationId))
        // Same rule as the other posts: no POST_NOTIFICATIONS only means the
        // notice is ignored, never that capture stops.
        runCatching { notifications.notify(notice.notificationId, builder.build()) }
    }

    /**
     * Renders the one-per-conversation notification: InboxStyle lines oldest
     * to newest, count in the title and the stack summary as the collapsed
     * body. Actions are added only when they can actually run.
     */
    private fun postStack(stack: InboxStackNotification, channelId: String) {
        val builder = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(stack.title)
            .setContentText(stack.text)
            .setSubText(stack.appLabel)
            .setStyle(
                NotificationCompat.InboxStyle()
                    .setBigContentTitle(stack.title)
                    .setSummaryText(stack.appLabel)
                    .also { style -> stack.lines.forEach(style::addLine) }
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            // Updating the stack must not buzz again; the first post still does.
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setContentIntent(openAlertsIntent(stack.notificationId))

        // T7b follow-up: a processed alert replaces the quiet notice on the
        // same id; keeping the extras lets a tap on that notification close the
        // conversation and offer the suggestion too.
        if (QuietNoticeRegistry.contains(stack.conversationKey)) {
            builder.addExtras(quietExtras(stack.app, stack.conversation))
        }

        if (stack.suggestedReply.isNotBlank() &&
            runCatching { ReplyActionRegistry.has(stack.conversationKey) }.getOrDefault(false)
        ) {
            builder.addAction(replyAction(stack))
        }
        if (stack.isGroup) {
            builder.addAction(digestAction(stack))
        }

        // A notification is a side effect, never a reason to stop the loop:
        // without POST_NOTIFICATIONS the system ignores the post.
        runCatching { notifications.notify(stack.notificationId, builder.build()) }
    }

    /** One-tap "Responder" with the stack's ready suggestion. */
    private fun replyAction(stack: InboxStackNotification): NotificationCompat.Action {
        val intent = Intent(context, InboxStackActionReceiver::class.java).apply {
            action = InboxStackActionReceiver.ACTION_REPLY
            putExtra(InboxStackActionReceiver.EXTRA_CONVERSATION_KEY, stack.conversationKey)
            putExtra(InboxStackActionReceiver.EXTRA_APP, stack.app)
            putExtra(InboxStackActionReceiver.EXTRA_CONVERSATION, stack.conversation)
            putExtra(InboxStackActionReceiver.EXTRA_TEXT, stack.suggestedReply)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            stack.notificationId,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_send,
            "Responder",
            pendingIntent
        ).build()
    }

    /** Groups only: run the existing conversation digest on demand. */
    private fun digestAction(stack: InboxStackNotification): NotificationCompat.Action {
        val intent = Intent(context, InboxStackActionReceiver::class.java).apply {
            action = InboxStackActionReceiver.ACTION_DIGEST
            putExtra(InboxStackActionReceiver.EXTRA_CONVERSATION_KEY, stack.conversationKey)
            putExtra(InboxStackActionReceiver.EXTRA_APP, stack.app)
            putExtra(InboxStackActionReceiver.EXTRA_CONVERSATION, stack.conversation)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            stack.notificationId xor 0x2A2A,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_agenda,
            "Resumir ahora",
            pendingIntent
        ).build()
    }

    private fun post(
        notificationId: Int,
        channelId: String,
        title: String,
        text: String,
        appLabel: String
    ) {
        val notification = NotificationCompat.Builder(context, channelId)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setSubText(appLabel)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAlertsIntent(notificationId))
            .build()

        runCatching { notifications.notify(notificationId, notification) }
    }

    private fun openAlertsIntent(requestCode: Int): PendingIntent =
        alertsIntent(context, requestCode)

    /** T7b: the tap on IDUPI's own notice must carry the conversation identity. */
    private fun quietExtras(app: String, conversation: String): Bundle = Bundle().apply {
        putString(EXTRA_QUIET_APP, app)
        putString(EXTRA_QUIET_CONVERSATION, conversation)
    }

    private fun createChannels() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        manager.createNotificationChannel(
            NotificationChannel(
                REMINDER_CHANNEL_ID,
                REMINDER_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Recordatorios de mensajes importantes sin responder"
                enableVibration(true)
            }
        )
        // The "Alertas IDUPI" channel may already exist from
        // SupervisorNotificationManager; creating it again is a no-op for an
        // existing channel and keeps this service self-contained when it is
        // the first component the system starts in a fresh process.
        manager.createNotificationChannel(
            NotificationChannel(
                SupervisorNotificationManager.CHANNEL_ID,
                SupervisorNotificationManager.CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Alertas en tiempo real de la app IDUPI"
            }
        )
    }

    private fun notificationId(tag: String, itemId: String): Int =
        ("$tag:$itemId").hashCode() and 0x7FFFFFFF

    /**
     * T7b: created on the first quiet post only, so a build with the toggle off
     * leaves the phone exactly as before.
     */
    private fun ensureQuietChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                QUIET_CHANNEL_ID,
                QUIET_CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Mensajes de las apps que sigues, avisados por IDUPI"
                enableVibration(true)
            }
        )
    }

    companion object {
        /**
         * notification-flow T7b: IDUPI's own audible channel for messages from
         * quiet packages; high importance so it sounds and shows a heads-up.
         */
        const val QUIET_CHANNEL_ID = "idupi_inbox_quiet_messages"
        const val QUIET_CHANNEL_NAME = "Mensajes de tus apps"

        /**
         * T7b follow-up: extras on IDUPI's own quiet notice. The content intent
         * opens the source app, so the listener reads these in
         * `onNotificationRemoved` to close the conversation and offer the
         * suggestion; the processed alert that replaces the notice keeps them.
         */
        const val EXTRA_QUIET_APP = "com.idupi.app.extra.QUIET_APP"
        const val EXTRA_QUIET_CONVERSATION = "com.idupi.app.extra.QUIET_CONVERSATION"

        /** Channel id agreed for reminders; "Recordatorios IDUPI" in the system UI. */
        const val REMINDER_CHANNEL_ID = "idupi_inbox_reminders"
        const val REMINDER_CHANNEL_NAME = "Recordatorios IDUPI"

        /**
         * alerts-flow A1: the single silent summary that replaces the pile of
         * captured notifications the owner no longer needs in the shade.
         */
        const val SUMMARY_CHANNEL_ID = "idupi_inbox_capture_summary"
        const val SUMMARY_CHANNEL_NAME = "Resumen de Alertas"

        /** Extra that makes [MainActivity] open Alertas on a notification tap. */
        const val EXTRA_OPEN_ALERTS = "com.idupi.app.extra.OPEN_ALERTS"

        private const val ANSWER_TAG = "inbox_answer"

        /** Fixed id: the summary updates in place instead of stacking. */
        private const val SUMMARY_NOTIFICATION_ID = 24_001

        /**
         * Posts/updates IDUPI's one-line summary of what it captured and
         * cleared from the shade since the owner last opened Alertas. Silent
         * by construction: low-importance channel, no sound or vibration, and
         * [NotificationCompat.Builder.setOnlyAlertOnce] so an update never
         * re-alerts.
         */
        fun showCaptureSummary(context: Context, total: Int, important: Int) {
            ensureSummaryChannel(context)
            val notification = NotificationCompat.Builder(context, SUMMARY_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(SUMMARY_CHANNEL_NAME)
                .setContentText(InboxCaptureSummary.text(total, important))
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setAutoCancel(true)
                .setContentIntent(alertsIntent(context, SUMMARY_NOTIFICATION_ID))
                .build()

            // Same rule as the other posts: without POST_NOTIFICATIONS the
            // system ignores it and that is not a reason to stop capturing.
            runCatching {
                NotificationManagerCompat.from(context)
                    .notify(SUMMARY_NOTIFICATION_ID, notification)
            }
        }

        /** Removes the summary once the owner is looking at Alertas. */
        fun clearCaptureSummary(context: Context) {
            runCatching {
                NotificationManagerCompat.from(context).cancel(SUMMARY_NOTIFICATION_ID)
            }
        }

        private fun ensureSummaryChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(
                NotificationChannel(
                    SUMMARY_CHANNEL_ID,
                    SUMMARY_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description =
                        "Una sola notificación con lo que IDUPI capturó y ya está en Alertas"
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
            )
        }

        private fun alertsIntent(context: Context, requestCode: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_OPEN_ALERTS, true)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
    }
}
