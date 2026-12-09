package com.idupi.app.data.phone.guardian

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.idupi.app.data.edition.EditionFeatures
import kotlinx.coroutines.CancellationException

/**
 * One guardian pass in the background (phone-guardian T2): the 6 h periodic
 * work and the screen-off one both land here. A pass with per-app failures is
 * still a successful run; the report carries the failures and the next tick
 * retries.
 */
class GuardianWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val context = applicationContext
        if (!EditionFeatures.phoneShell) {
            // Work scheduled before switching to the Google Play edition.
            GuardianScheduler.setEnabled(context, false)
            return Result.success()
        }
        if (!GuardianStore(context).load().enabled) return Result.success()
        val screenOff = inputData.getBoolean(KEY_SCREEN_OFF, false)
        return try {
            val report = GuardianRunner(context).runPass(screenOff)
            Log.i(
                GuardianRunner.TAG,
                "worker done screenOff=$screenOff apps=${report.apps} " +
                    "failures=${report.failures}",
            )
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(GuardianRunner.TAG, "worker failed: ${error.javaClass.simpleName}")
            Result.success()
        }
    }

    companion object {
        const val KEY_SCREEN_OFF = "screenOff"
    }
}
