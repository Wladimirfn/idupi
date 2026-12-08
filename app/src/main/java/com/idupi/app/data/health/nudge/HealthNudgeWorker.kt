package com.idupi.app.data.health.nudge

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/**
 * Hourly background pass of the health nudge (task D1), the same WorkManager
 * pattern as the guardian. The switch is re-read every run, so turning
 * "Recordatorios de salud" off also stops an already-scheduled pass without
 * waiting for the cancel to propagate.
 */
class HealthNudgeWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!HealthNudgeStore(context).load().enabled) return Result.success()
        return try {
            HealthNudgeEngine(context).runOnce()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("HealthNudge", "worker failed: ${error.javaClass.simpleName}")
            Result.success()
        }
    }
}
