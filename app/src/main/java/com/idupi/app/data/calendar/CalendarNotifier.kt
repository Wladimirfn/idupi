package com.idupi.app.data.calendar

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.idupi.app.MainActivity
import com.idupi.app.domain.model.PhoneCalendarProposal
import java.time.ZoneId

/**
 * Local notification for a fresh PC proposal (phone-calendar T3).
 *
 * The proposal only becomes an event after the owner approves it on the phone,
 * so the ping is a nudge, not a result. Tapping opens Agenda.
 */
class CalendarNotifier(private val context: Context) {

    private val notifications = NotificationManagerCompat.from(context)

    fun showNewProposal(proposal: PhoneCalendarProposal) {
        createChannel()
        val title = proposal.title.ifBlank { "Propuesta de evento" }
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Nueva propuesta de evento desde el PC")
            .setContentText(title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(title))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(openAgendaIntent(proposal.id))
            .build()
        // Without POST_NOTIFICATIONS the system ignores the post; a
        // notification is never a reason to stop the reporter loop.
        runCatching {
            notifications.notify(notificationId(proposal.id), notification)
        }
    }

    /**
     * polish-round T4: the PC auto-accepted a proposal and the phone wrote it.
     * One notice per proposal, "Agendé: <título> · <fecha hora>", with a
     * "Deshacer" action available for [CalendarAutoAccept.UNDO_WINDOW_MS].
     */
    fun showAutoAccepted(
        proposal: PhoneCalendarProposal,
        zone: ZoneId = ZoneId.systemDefault(),
    ) {
        createChannel()
        val title = proposal.title.ifBlank { "Evento" }
        val whenText = CalendarAutoAccept.whenLabel(proposal, zone)
        val summary = if (whenText.isBlank()) title else "$title · $whenText"
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("Agendé")
            .setContentText(summary)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText(CalendarAutoAccept.notificationText(proposal, zone))
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setTimeoutAfter(CalendarAutoAccept.UNDO_WINDOW_MS)
            .setContentIntent(openAgendaIntent(proposal.id))
            .addAction(undoAction(proposal))
            .build()
        runCatching {
            notifications.notify(autoAcceptedNotificationId(proposal.id), notification)
        }
    }

    /** Removes the auto-accept notice (after undo or when it expires). */
    fun cancelAutoAccepted(proposalId: String) {
        runCatching { notifications.cancel(autoAcceptedNotificationId(proposalId)) }
    }

    private fun undoAction(proposal: PhoneCalendarProposal): NotificationCompat.Action {
        val intent = Intent(context, CalendarUndoReceiver::class.java).apply {
            action = CalendarUndoReceiver.ACTION_UNDO
            putExtra(CalendarUndoReceiver.EXTRA_PROPOSAL_ID, proposal.id)
            putExtra(CalendarUndoReceiver.EXTRA_EVENT_ID, proposal.eventId)
            putExtra(CalendarUndoReceiver.EXTRA_AUTO_ACCEPTED_AT, proposal.autoAcceptedAt)
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            autoAcceptedNotificationId(proposal.id),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Action.Builder(
            android.R.drawable.ic_menu_close_clear_cancel,
            "Deshacer",
            pendingIntent,
        ).build()
    }

    private fun autoAcceptedNotificationId(proposalId: String): Int =
        ("calendar_auto_accepted:$proposalId").hashCode() and 0x7FFFFFFF

    private fun openAgendaIntent(proposalId: String): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_OPEN_AGENDA, true)
        }
        return PendingIntent.getActivity(
            context,
            notificationId(proposalId),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager =
            context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                CHANNEL_NAME,
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Propuestas de eventos que llegan desde la PC"
            }
        )
    }

    private fun notificationId(proposalId: String): Int =
        ("calendar_proposal:$proposalId").hashCode() and 0x7FFFFFFF

    companion object {
        const val CHANNEL_ID = "idupi_calendar"
        const val CHANNEL_NAME = "Calendario IDUPI"

        /** Extra that makes [MainActivity] open Agenda on a notification tap. */
        const val EXTRA_OPEN_AGENDA = "com.idupi.app.extra.OPEN_AGENDA"
    }
}
