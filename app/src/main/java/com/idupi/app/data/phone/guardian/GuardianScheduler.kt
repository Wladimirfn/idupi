package com.idupi.app.data.phone.guardian

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import java.util.concurrent.TimeUnit

/**
 * WorkManager schedule and screen-off trigger for the guardian
 * (phone-guardian T2).
 *
 * The 6 h periodic pass is a unique periodic work. The screen-off pass is a
 * one-time work throttled to at most once every 30 min, persisted in the
 * guardian state so a process restart does not bypass it. The receiver is
 * registered from the existing long-lived hosts (notification listener and
 * accessibility service), exactly like the other reporters.
 */
object GuardianScheduler {

    private const val PERIODIC_WORK = "idupi-guardian-periodic"
    private const val SCREEN_OFF_WORK = "idupi-guardian-screen-off"
    private const val PERIOD_HOURS = 6L
    const val SCREEN_OFF_MIN_INTERVAL_MS = 30 * 60_000L

    private var receiver: BroadcastReceiver? = null

    /** Registers the screen-off receiver once and syncs the periodic schedule. */
    @Synchronized
    fun attach(context: Context) {
        val appContext = context.applicationContext
        if (receiver == null) {
            val screenOff = object : BroadcastReceiver() {
                override fun onReceive(receiverContext: Context?, intent: Intent?) {
                    if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                        onScreenOff(appContext)
                    }
                }
            }
            ContextCompat.registerReceiver(
                appContext,
                screenOff,
                IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiver = screenOff
        }
        if (GuardianStore(appContext).load().enabled) {
            enqueuePeriodic(appContext)
        }
    }

    /** Toggle from Ajustes: schedule or cancel the background passes. */
    fun setEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        if (enabled) {
            attach(appContext)
            enqueuePeriodic(appContext)
        } else {
            WorkManager.getInstance(appContext).cancelUniqueWork(PERIODIC_WORK)
            WorkManager.getInstance(appContext).cancelUniqueWork(SCREEN_OFF_WORK)
        }
    }

    private fun onScreenOff(context: Context) {
        val store = GuardianStore(context)
        val state = store.load()
        if (!state.enabled) return
        val now = System.currentTimeMillis()
        if (now - state.lastScreenOffPassAtMillis < SCREEN_OFF_MIN_INTERVAL_MS) return
        store.markScreenOffPass(now)
        val request = OneTimeWorkRequestBuilder<GuardianWorker>()
            .setInputData(workDataOf(GuardianWorker.KEY_SCREEN_OFF to true))
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(SCREEN_OFF_WORK, ExistingWorkPolicy.REPLACE, request)
    }

    private fun enqueuePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<GuardianWorker>(
            PERIOD_HOURS,
            TimeUnit.HOURS,
        ).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK,
            ExistingPeriodicWorkPolicy.UPDATE,
            request,
        )
    }
}
