package com.idupi.app.data.health.nudge

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

/**
 * WorkManager schedule of the health nudge (task D1): one unique hourly
 * periodic pass, no exact alarms. [attach] is idempotent and only schedules
 * while the owner switch is on; [setEnabled] applies a toggle immediately.
 */
object HealthNudgeScheduler {

    private const val PERIODIC_WORK = "idupi-health-nudge-periodic"
    private const val PERIOD_HOURS = 1L

    @Synchronized
    fun attach(context: Context) {
        val appContext = context.applicationContext
        if (HealthNudgeStore(appContext).load().enabled) enqueuePeriodic(appContext)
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
        val request = PeriodicWorkRequestBuilder<HealthNudgeWorker>(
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
