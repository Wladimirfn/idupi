package com.idupi.app.data.health.nudge

import android.content.Context
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.health.AndroidHealthSources
import com.idupi.app.data.health.HealthConnectReader
import com.idupi.app.data.health.PulseRouteDiagnosis
import com.idupi.app.data.health.PulseRouteDiagnostics
import com.idupi.app.domain.model.HealthSummary
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.Instant
import kotlinx.coroutines.CancellationException

/**
 * One background evaluation of the health nudge (task D1).
 *
 * It asks the PC for the 14-day summary, reads the phone's hourly steps, lets
 * [HealthNudgePolicy] pick at most one nudge, persists the bookkeeping and
 * posts the low-importance notification. Any failure is a quiet no-op: a nudge
 * is never a reason to fail a worker run.
 */
class HealthNudgeEngine(
    private val context: Context,
    private val loadSummary: suspend (Int) -> HealthSummary = {
        IduPiClientProvider.client.getHealthSummary(it)
    },
    private val loadHourly: suspend () -> Map<LocalDate, List<Int>> = {
        HealthHourlyStepsReader(context).read()
    },
    // Structured pulse-route evidence: which app produced the last heart-rate
    // sample and which installed apps can write to Health Connect. Any failure
    // is a quiet null, which keeps the generic copy; no health value is logged.
    private val loadPulseRoute: suspend () -> PulseRouteDiagnostics? = {
        try {
            val reader = HealthConnectReader(context)
            PulseRouteDiagnosis.from(
                lastHeartRateApp = reader.readLastHeartRateOriginPackage(),
                installedApps = AndroidHealthSources(context)
                    .installedApps(reader.readOriginPackages()),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "pulse route unavailable: ${error.javaClass.simpleName}")
            null
        }
    },
    private val store: HealthNudgeStore = HealthNudgeStore(context),
    private val notifier: HealthNudgeNotifier = HealthNudgeNotifier(context),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    suspend fun runOnce(): HealthNudgeKind? {
        val state = store.load()
        if (!state.enabled) return null

        val nowMs = nowMillis()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDateTime()

        val summary = try {
            loadSummary(HealthNudgePolicy.LOOKBACK_DAYS)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "summary unavailable: ${error.javaClass.simpleName}")
            return null
        }

        val hourly = try {
            loadHourly()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "hourly steps unavailable: ${error.javaClass.simpleName}")
            emptyMap()
        }

        val days = HealthNudgePolicy.daysFrom(
            summary = summary,
            hourly = hourly,
            today = now.toLocalDate(),
            lookbackDays = HealthNudgePolicy.LOOKBACK_DAYS,
        )
        val pulse = loadPulseRoute()
        val decision = HealthNudgePolicy.decide(days, now, nowMs, state, pulse) ?: return null

        // Nothing pings at night, whatever the kind: the worker runs hourly and
        // the owner only sees it again after 08:00.
        if (now.hour >= HealthNudgePolicy.QUIET_START_HOUR ||
            now.hour < HealthNudgePolicy.QUIET_END_HOUR
        ) {
            return null
        }

        store.save(HealthNudgePolicy.markAsked(state, decision, now, nowMs))
        notifier.show(decision)
        Log.i(TAG, "delivered kind=${decision.kind.token}")
        return decision.kind
    }

    private companion object {
        const val TAG = "HealthNudge"
    }
}
