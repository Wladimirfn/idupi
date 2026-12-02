package com.idupi.app.data.car

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.idupi.app.R
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * Posts and clears Android Auto-compatible [NotificationCompat.MessagingStyle]
 * notifications for incoming alerts and hands-free IDUPI assistant queries.
 *
 * Works on real car head units with sideloaded APKs (no Google Play gate) when
 * Android Auto's "Unknown Sources" developer option is enabled. Every posted
 * card exposes native car "Reply" (only when replyable) and "Mark as read"
 * semantic actions, and all car notifications on [CHANNEL_ID] are cleared
 * automatically when the phone unplugs from the car.
 */
object CarMessagingBridge {

    private const val TAG = "IdupiCarMessaging"
    const val CHANNEL_ID = "idupi_android_auto_messages"

    const val ACTION_CAR_REPLY = "com.idupi.app.car.ACTION_REPLY"
    const val ACTION_CAR_MARK_READ = "com.idupi.app.car.ACTION_MARK_READ"

    const val EXTRA_VOICE_REPLY = "com.idupi.app.car.EXTRA_VOICE_REPLY"
    const val EXTRA_TARGET_KIND = "com.idupi.app.car.EXTRA_TARGET_KIND"
    const val EXTRA_CONVERSATION_KEY = "com.idupi.app.car.EXTRA_CONVERSATION_KEY"
    const val EXTRA_NOTIFICATION_ID = "com.idupi.app.car.EXTRA_NOTIFICATION_ID"

    const val KIND_ASSISTANT = "assistant"
    const val KIND_ALERT = "alert"

    const val ASSISTANT_CONVERSATION_KEY = "idupi_car_assistant"
    const val ASSISTANT_NOTIFICATION_ID = 94_100
    private const val ALERT_NOTIFICATION_BASE_ID = 94_200
    private const val ALERT_NOTIFICATION_MODULO = 16_384

    const val DEFAULT_ASSISTANT_PROMPT =
        "Toca Responder para hablarle a IDUPI con el micrófono del volante."

    private val activeIds: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap())

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "IDUPI en Android Auto",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Avisos y respuestas por voz de IDUPI mientras conduces con Android Auto."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    /**
     * Posts (or updates) the interactive "IDUPI Asistente" card on Android Auto.
     * Tapping Reply on the car screen lets the driver speak directly to IDUPI.
     */
    fun postAssistantCard(
        context: Context,
        messageText: String = DEFAULT_ASSISTANT_PROMPT,
        alertUser: Boolean = true,
    ): Boolean {
        val appContext = context.applicationContext
        if (!canPostNotifications(appContext)) return false
        ensureChannel(appContext)

        val cleanText = CarAudioPolicy.cleanForCarTts(messageText, maxChars = 420)
            .ifBlank { DEFAULT_ASSISTANT_PROMPT }

        val me = Person.Builder().setName("Conductor").build()
        val assistant = Person.Builder().setName("IDUPI Asistente").setKey(ASSISTANT_CONVERSATION_KEY).build()
        val style = NotificationCompat.MessagingStyle(me)
            .setGroupConversation(false)
            .addMessage(cleanText, System.currentTimeMillis(), assistant)

        val notification = buildCarMessageNotification(
            context = appContext,
            notificationId = ASSISTANT_NOTIFICATION_ID,
            targetKind = KIND_ASSISTANT,
            conversationKey = ASSISTANT_CONVERSATION_KEY,
            replyLabel = "Hablar con IDUPI",
            canReply = true,
            style = style,
            alertUser = alertUser,
        )

        return runCatching {
            NotificationManagerCompat.from(appContext).notify(ASSISTANT_NOTIFICATION_ID, notification)
            activeIds.add(ASSISTANT_NOTIFICATION_ID)
            true
        }.onFailure { error ->
            Log.w(TAG, "could not post car assistant card: ${error.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    /**
     * Posts a driving-safe Android Auto MessagingStyle card for an incoming alert.
     * Exposes Reply ONLY when [canReply] is true (live entry in ReplyActionRegistry),
     * preserves group conversation titles, and carries recent unread lines.
     */
    fun postAlertCard(
        context: Context,
        conversationKey: String,
        senderLabel: String,
        appLabel: String,
        messageText: String,
        canReply: Boolean = false,
        isGroup: Boolean = false,
        conversationTitle: String? = null,
        recentMessages: List<Pair<String, String>> = emptyList(),
        alertUser: Boolean = true,
    ): Boolean {
        val appContext = context.applicationContext
        if (!canPostNotifications(appContext)) return false
        val cleanText = CarAudioPolicy.cleanForCarTts(messageText, maxChars = 320)
        if (cleanText.isEmpty()) return false
        ensureChannel(appContext)

        val notificationId = alertNotificationId(conversationKey)
        val displaySender = senderLabel.trim().ifBlank { appLabel.trim().ifBlank { "Aviso" } }
        val fullSender = if (appLabel.isNotBlank() && !displaySender.contains(appLabel, ignoreCase = true)) {
            "$displaySender ($appLabel)"
        } else {
            displaySender
        }

        val me = Person.Builder().setName("Yo").build()
        val style = NotificationCompat.MessagingStyle(me)
            .setGroupConversation(isGroup)
        if (isGroup && !conversationTitle.isNullOrBlank()) {
            val groupLabel = if (appLabel.isNotBlank() && !conversationTitle.contains(appLabel, ignoreCase = true)) {
                "$conversationTitle ($appLabel)"
            } else {
                conversationTitle
            }
            style.setConversationTitle(groupLabel)
        }

        val now = System.currentTimeMillis()
        if (recentMessages.isNotEmpty()) {
            recentMessages.takeLast(4).forEachIndexed { idx, (msgSender, msgBody) ->
                val cleanBody = CarAudioPolicy.cleanForCarTts(msgBody, maxChars = 220)
                if (cleanBody.isNotEmpty()) {
                    val name = msgSender.trim().ifBlank { displaySender }
                    val person = Person.Builder()
                        .setName(if (isGroup) name else fullSender)
                        .setKey("$conversationKey:$name")
                        .build()
                    style.addMessage(cleanBody, now - ((recentMessages.size - idx) * 1_000L), person)
                }
            }
        } else {
            val sender = Person.Builder()
                .setName(if (isGroup) displaySender else fullSender)
                .setKey(conversationKey)
                .build()
            style.addMessage(cleanText, now, sender)
        }

        val notification = buildCarMessageNotification(
            context = appContext,
            notificationId = notificationId,
            targetKind = KIND_ALERT,
            conversationKey = conversationKey,
            replyLabel = "Responder a $displaySender",
            canReply = canReply,
            style = style,
            alertUser = alertUser,
        )

        return runCatching {
            NotificationManagerCompat.from(appContext).notify(notificationId, notification)
            activeIds.add(notificationId)
            true
        }.onFailure { error ->
            Log.w(TAG, "could not post car alert card: ${error.javaClass.simpleName}")
        }.getOrDefault(false)
    }

    fun cancelNotification(context: Context, notificationId: Int) {
        activeIds.remove(notificationId)
        runCatching { NotificationManagerCompat.from(context.applicationContext).cancel(notificationId) }
    }

    /** Removes every Android Auto card posted on [CHANNEL_ID], surviving process restarts. */
    fun clearCarNotifications(context: Context) {
        val appContext = context.applicationContext
        val compat = NotificationManagerCompat.from(appContext)
        val tracked = activeIds.toList() + ASSISTANT_NOTIFICATION_ID
        activeIds.clear()
        tracked.distinct().forEach { id ->
            runCatching { compat.cancel(id) }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                val nm = appContext.getSystemService(NotificationManager::class.java) ?: return
                nm.activeNotifications
                    .filter { it.notification.channelId == CHANNEL_ID }
                    .forEach { nm.cancel(it.tag, it.id) }
            }
        }
    }

    fun alertNotificationId(conversationKey: String): Int =
        ALERT_NOTIFICATION_BASE_ID + ((conversationKey.hashCode() and 0x7FFFFFFF) % ALERT_NOTIFICATION_MODULO)

    private fun buildCarMessageNotification(
        context: Context,
        notificationId: Int,
        targetKind: String,
        conversationKey: String,
        replyLabel: String,
        canReply: Boolean,
        style: NotificationCompat.MessagingStyle,
        alertUser: Boolean,
    ) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.idupi_mark)
        .setStyle(style)
        .setCategory(NotificationCompat.CATEGORY_MESSAGE)
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setSilent(!alertUser)
        .setOnlyAlertOnce(!alertUser)
        .setAutoCancel(false)
        .apply {
            if (canReply) {
                addAction(buildReplyAction(context, notificationId, targetKind, conversationKey, replyLabel))
            }
            addAction(buildMarkReadAction(context, notificationId, targetKind, conversationKey))
        }
        .build()

    private fun buildReplyAction(
        context: Context,
        notificationId: Int,
        targetKind: String,
        conversationKey: String,
        replyLabel: String,
    ): NotificationCompat.Action {
        val remoteInput = RemoteInput.Builder(EXTRA_VOICE_REPLY)
            .setLabel(replyLabel)
            .build()
        val intent = Intent(context, CarMessagingReceiver::class.java).apply {
            action = ACTION_CAR_REPLY
            putExtra(EXTRA_TARGET_KIND, targetKind)
            putExtra(EXTRA_CONVERSATION_KEY, conversationKey)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        // Explicit component Intent + FLAG_MUTABLE is required by Android for RemoteInput delivery.
        val pending = PendingIntent.getBroadcast(
            context,
            notificationId * 2,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        return NotificationCompat.Action.Builder(
            R.drawable.ic_bubble_chat,
            "Responder",
            pending,
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .addRemoteInput(remoteInput)
            .build()
    }

    private fun buildMarkReadAction(
        context: Context,
        notificationId: Int,
        targetKind: String,
        conversationKey: String,
    ): NotificationCompat.Action {
        val intent = Intent(context, CarMessagingReceiver::class.java).apply {
            action = ACTION_CAR_MARK_READ
            putExtra(EXTRA_TARGET_KIND, targetKind)
            putExtra(EXTRA_CONVERSATION_KEY, conversationKey)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        val pending = PendingIntent.getBroadcast(
            context,
            notificationId * 2 + 1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            R.drawable.ic_inbox_clear,
            "Marcar como leído",
            pending,
        )
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    private fun canPostNotifications(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
    }
}
