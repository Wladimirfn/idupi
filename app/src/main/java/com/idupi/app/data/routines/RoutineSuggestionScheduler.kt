package com.idupi.app.data.routines

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * WorkManager schedule of routine suggestions (task H1): one unique hourly
 * periodic pass, no exact alarms. [attach] is idempotent and only schedules
 * while the owner switch is on; [setEnabled] applies a toggle immediately.
 */
object RoutineSuggestionScheduler {

    private const val PERIODIC_WORK = "idupi-routine-suggestion-periodic"
    private const val PERIOD_HOURS = 1L

    @Synchronized
    fun attach(context: Context) {
        val appContext = context.applicationContext
        if (RoutineSuggestionStore(appContext).load().enabled) enqueuePeriodic(appContext)
    }

    @Synchronized
    fun setEnabled(context: Context, enabled: Boolean) {
        val appContext = context.applicationContext
        if (enabled) {
            enqueuePeriodic(appContext)
        } else {
            WorkManager.getInstance(appContext).cancelUniqueWork(PERIODIC_WORK)
        }
    }

    private fun enqueuePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<RoutineSuggestionWorker>(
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
