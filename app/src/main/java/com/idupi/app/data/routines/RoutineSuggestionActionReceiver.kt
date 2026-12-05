package com.idupi.app.data.routines

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat

/**
 * "No me sugieras esto" on a routine suggestion (task H1): silences the kind
 * for seven days and removes the notification. Explicit and unexported; only
 * IDUPI's own immutable PendingIntent reaches it.
 */
class RoutineSuggestionActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DISMISS) return
        val kind = RoutineSuggestionKind.fromToken(intent.getStringExtra(EXTRA_KIND))
            ?: return
        val appContext = context.applicationContext
        RoutineSuggestionStore(appContext).dismiss(kind, System.currentTimeMillis())
        runCatching {
            NotificationManagerCompat.from(appContext)
                .cancel(BASE_ID + kind.ordinal)
        }
    }

    companion object {
        const val ACTION_DISMISS = "com.idupi.app.action.DISMISS_ROUTINE_SUGGESTION"
        const val EXTRA_KIND = "com.idupi.app.extra.ROUTINE_KIND"
        private const val BASE_ID = 0x1D0E0
    }
}
