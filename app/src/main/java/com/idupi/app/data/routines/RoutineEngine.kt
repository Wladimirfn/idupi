package com.idupi.app.data.routines

import android.content.Context
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.health.meals.HealthMealStore
import com.idupi.app.domain.model.PtyInfo
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.CancellationException

/**
 * One background evaluation of routine suggestions (task H1).
 *
 * Reads usage (app routines + wake hour), the food log (meal routines), the
 * next system alarm and the PC's terminals (unfinished work), lets
 * [RoutineSuggestionPolicy] pick at most one suggestion, persists the
 * bookkeeping and posts the low-importance notification. Any failure is a
 * quiet no-op: a suggestion is never a reason to fail a worker run.
 */
class RoutineEngine(
    private val context: Context,
    private val store: RoutineSuggestionStore = RoutineSuggestionStore(context),
    private val notifier: RoutineSuggestionNotifier = RoutineSuggestionNotifier(context),
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val loadSessions: (Long) -> List<RoutineUsageSession>? = { now ->
        RoutineUsageCollector(context).collect(now, zone)
    },
    private val loadMeals: () -> List<com.idupi.app.data.health.meals.HealthMealEntry> = {
        HealthMealStore(context).load()
    },
    private val loadAlarm: (Long) -> NextAlarm? = { now ->
        RoutineAlarmReader(context).nextAlarm(now, zone)
    },
    private val loadPtys: suspend () -> List<PtyInfo> = {
        IduPiClientProvider.client.listPtys()
    },
    private val categoryOf: (String) -> RoutineCategory = RoutineUsageCollector(context)::categoryOf,
    private val selfPackage: String = context.packageName,
) {

    suspend fun runOnce(): RoutineSuggestion? {
        val state = store.load()
        if (!state.enabled) return null

        val nowMs = nowMillis()
        val now = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDateTime()
        if (!RoutineSuggestionPolicy.withinWakingHours(now.toLocalTime())) return null

        val learning = routineLearning(nowMs)
        val mealWindows = runCatching {
            RoutineMealReader.windows(loadMeals(), now.toLocalDate(), zone)
        }.getOrDefault(emptyList())
        val alarm = runCatching { loadAlarm(nowMs) }.getOrNull()
        val projects = RoutineProjectReader().read(loadPtys, zone, nowMs)

        val input = RoutineSuggestionInput(
            now = now,
            nowMillis = nowMs,
            zone = zone,
            learning = learning,
            mealWindows = mealWindows,
            nextAlarmMinuteOfDay = alarm?.minuteOfDay,
            nextAlarmIsTodayEvening = alarm?.isTodayEvening ?: false,
            projects = projects,
        )
        val decision = RoutineSuggestionPolicy.decide(input, state) ?: return null

        store.save(RoutineSuggestionPolicy.markSuggested(state, decision, now, nowMs))
        notifier.show(decision)
        Log.i(TAG, "delivered kind=${decision.kind.token}")
        return decision
    }

    /**
     * Only the aggregated histograms leave [RoutineLearner]; raw sessions are
     * dropped here. A missing usage-access grant yields no app routines.
     */
    private fun routineLearning(nowMs: Long): RoutineLearning {
        val sessions = try {
            loadSessions(nowMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.d(TAG, "usage unavailable: ${error.javaClass.simpleName}")
            null
        } ?: return RoutineLearning()

        val own = { packageName: String ->
            packageName == selfPackage
        }
        val usable = sessions
            .filterNot { own(it.packageName) }
            .filter { it.packageName.isNotBlank() }
        return RoutineLearner.learn(
            sessions = usable,
            nowMillis = nowMs,
            zone = zone,
            categoryOf = categoryOf,
        )
    }

    private companion object {
        const val TAG = "RoutineSuggestion"
    }
}
