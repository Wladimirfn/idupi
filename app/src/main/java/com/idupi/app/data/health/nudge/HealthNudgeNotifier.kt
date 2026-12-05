package com.idupi.app.data.health.nudge

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.idupi.app.MainActivity
import com.idupi.app.data.notification.IduPiWaterDropSound

/**
 * Low-importance salud notification (task D1). It reuses the shared water-drop
 * channel twins so the owner's notification-sound switch still applies, and a
 * tap opens Salud.
 *
 * The body is neutral Spanish copy from the policy; nothing is logged.
 */
class HealthNudgeNotifier(private val context: Context) {

    private val notifications = NotificationManagerCompat.from(context)

    fun show(decision: HealthNudgeDecision) {
        createChannel()
        val notification = NotificationCompat.Builder(
            context,
            IduPiWaterDropSound.channelId(CHANNEL_ID),
        )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(decision.title)
            .setContentText(decision.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(decision.body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(openSaludIntent())
            .build()
        // Without POST_NOTIFICATIONS the system ignores the post; a nudge is
        // never a reason to fail the worker.
        runCatching { notifications.notify(NOTIFICATION_ID, notification) }
    }

    private fun openSaludIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_HEALTH, true)
        }
        return PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        IduPiWaterDropSound.ensureChannels(
            context = context,
            baseId = CHANNEL_ID,
            name = CHANNEL_NAME,
            importance = NotificationManager.IMPORTANCE_LOW,
            description = "Recordatorios de salud de IDUPI",
            showBadge = false,
        )
    }

    companion object {
        const val CHANNEL_ID = "idupi_health_nudge"
        const val CHANNEL_NAME = "Recordatorios de salud"

        /** Extra that makes [MainActivity] open Salud on a notification tap. */
        const val EXTRA_OPEN_HEALTH = "com.idupi.app.extra.OPEN_HEALTH"

        private const val NOTIFICATION_ID = 0x1D0D1
    }
}
