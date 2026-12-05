package com.idupi.app.data.routines

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.idupi.app.data.notification.IduPiWaterDropSound

/**
 * Low-importance routine suggestion (task H1). Reuses the shared water-drop
 * channel twins so the owner's notification-sound switch still applies.
 *
 * Actions are immutable PendingIntents that either open IDUPI (Smart Control
 * PendingIntents run inside this app) or launch the app/alarm directly, plus a
 * "No me sugieras esto" that silences the kind for 7 days. The body is neutral
 * Spanish copy from the policy; nothing is logged.
 */
class RoutineSuggestionNotifier(private val context: Context) {

    private val notifications = NotificationManagerCompat.from(context)

    fun show(suggestion: RoutineSuggestion) {
        createChannel()
        val builder = NotificationCompat.Builder(
            context,
            IduPiWaterDropSound.channelId(CHANNEL_ID),
        )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(suggestion.title)
            .setContentText(suggestion.body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(suggestion.body))
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setAutoCancel(true)
            .setContentIntent(contentIntent(suggestion))
            .addAction(0, DISMISS_LABEL, dismissIntent(suggestion.kind))

        // "Abrir"/"Programar": a real action runs directly; "None" offers no
        // extra button, the tap still opens IDUPI.
        if (suggestion.actionLabel != null && suggestion.action !is RoutineAction.None) {
            builder.addAction(
                0,
                suggestion.actionLabel,
                actionIntent(suggestion.kind, suggestion.action),
            )
        }

        runCatching { notifications.notify(notificationId(suggestion.kind), builder.build()) }
    }

    private fun contentIntent(suggestion: RoutineSuggestion): PendingIntent {
        val action = suggestion.action
        return if (action is RoutineAction.OpenProject) {
            ptyIntent(action.ptyId)
        } else {
            openIdupiIntent()
        }
    }

    private fun actionIntent(kind: RoutineSuggestionKind, action: RoutineAction): PendingIntent =
        when (action) {
            is RoutineAction.OpenProject -> ptyIntent(action.ptyId)
            is RoutineAction.SetAlarm -> PendingIntent.getActivity(
                context,
                requestCode(kind, ACTION_OFFSET),
                RoutineAlarmIntent.intent(action.hour, action.minute),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            is RoutineAction.OpenApp -> PendingIntent.getActivity(
                context,
                requestCode(kind, ACTION_OFFSET),
                context.packageManager.getLaunchIntentForPackage(action.packageName)
                    ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ?: openIdupiIntentObject(),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            RoutineAction.None -> openIdupiIntent()
        }

    private fun dismissIntent(kind: RoutineSuggestionKind): PendingIntent {
        val intent = Intent(context, RoutineSuggestionActionReceiver::class.java).apply {
            action = RoutineSuggestionActionReceiver.ACTION_DISMISS
            putExtra(RoutineSuggestionActionReceiver.EXTRA_KIND, kind.token)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(kind, DISMISS_OFFSET),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ptyIntent(ptyId: String): PendingIntent {
        val intent = Intent(context, com.idupi.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(
                com.idupi.app.ui.navigation.AppNavigationIntents.EXTRA_OPEN_PTY,
                ptyId,
            )
        }
        return PendingIntent.getActivity(
            context,
            ptyId.hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun openIdupiIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        OPEN_OFFSET,
        openIdupiIntentObject(),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun openIdupiIntentObject(): Intent =
        Intent(context, com.idupi.app.MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    private fun createChannel() {
        IduPiWaterDropSound.ensureChannels(
            context = context,
            baseId = CHANNEL_ID,
            name = CHANNEL_NAME,
            importance = NotificationManager.IMPORTANCE_LOW,
            description = "Sugerencias de rutina de IDUPI",
            showBadge = false,
        )
    }

    private fun notificationId(kind: RoutineSuggestionKind): Int = BASE_ID + kind.ordinal

    private fun requestCode(kind: RoutineSuggestionKind, offset: Int): Int =
        BASE_ID + kind.ordinal + offset

    companion object {
        const val CHANNEL_ID = "idupi_routine_suggestion"
        const val CHANNEL_NAME = "Sugerencias de rutina"
        const val DISMISS_LABEL = "No me sugieras esto"

        private const val BASE_ID = 0x1D0E0
        private const val ACTION_OFFSET = 100
        private const val DISMISS_OFFSET = 200
        private const val OPEN_OFFSET = 300
    }
}
