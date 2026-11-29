package com.idupi.app.data.calendar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.domain.model.PhoneCalendarProposalStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/**
 * polish-round T4: the "Deshacer" action on the "Agendé" notice.
 *
 * Removes the local event with the same calendar store the insert used and
 * reports the rejection through the existing proposal decision route (the
 * server accepts it only inside the five-minute window). The local delete is
 * the owner-visible result, so it happens even if the PC is unreachable.
 */
class CalendarUndoReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_UNDO) return
        val proposalId = intent.getStringExtra(EXTRA_PROPOSAL_ID).orEmpty()
        if (proposalId.isBlank()) return
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID)
        val autoAcceptedAt = intent.getStringExtra(EXTRA_AUTO_ACCEPTED_AT)
        val appContext = context.applicationContext
        val notifier = CalendarNotifier(appContext)

        if (!CalendarAutoAccept.canUndo(autoAcceptedAt, System.currentTimeMillis())) {
            notifier.cancelAutoAccepted(proposalId)
            return
        }

        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val configured = IduPiClientProvider.configureFromStorage(appContext)
                val reject: (suspend () -> Boolean)? = if (configured) {
                    {
                        IduPiClientProvider.client.decidePhoneCalendarProposal(
                            proposalId,
                            PhoneCalendarProposalStatus.REJECTED,
                            null,
                        )
                        true
                    }
                } else {
                    null
                }
                val calendarStore = AndroidCalendarStore(appContext)
                CalendarUndo.run(
                    proposalId = proposalId,
                    eventId = eventId,
                    markers = SharedPreferencesCalendarAutoAcceptMarkerStore(appContext),
                    deleteEvent = { id -> calendarStore.deleteEvent(id) },
                    reject = reject,
                )
                notifier.cancelAutoAccepted(proposalId)
            } finally {
                pending.finish()
            }
        }
    }

    companion object {
        const val ACTION_UNDO = "com.idupi.app.action.CALENDAR_AUTO_ACCEPT_UNDO"
        const val EXTRA_PROPOSAL_ID = "com.idupi.app.extra.CALENDAR_PROPOSAL_ID"
        const val EXTRA_EVENT_ID = "com.idupi.app.extra.CALENDAR_EVENT_ID"
        const val EXTRA_AUTO_ACCEPTED_AT = "com.idupi.app.extra.CALENDAR_AUTO_ACCEPTED_AT"
    }
}
