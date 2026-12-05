package com.idupi.app.data.routines

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException

/**
 * Hourly background pass of routine suggestions (task H1), the same WorkManager
 * pattern as the health nudge. The switch is re-read every run, so turning
 * "Sugerencias de rutina" off also stops an already-scheduled pass without
 * waiting for the cancel to propagate.
 */
class RoutineSuggestionWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!RoutineSuggestionStore(context).load().enabled) return Result.success()
        return try {
            RoutineEngine(context).runOnce()
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("RoutineSuggestion", "worker failed: ${error.javaClass.simpleName}")
            Result.success()
        }
    }
}
