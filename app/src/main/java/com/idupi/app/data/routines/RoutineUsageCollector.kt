package com.idupi.app.data.routines

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.util.Log
import com.idupi.app.data.phone.isUsageAccessGranted
import com.idupi.app.data.phone.UsageEvent
import com.idupi.app.data.phone.UsageEventType
import java.time.Instant
import java.time.ZoneId

/**
 * Reads the last [RoutineLearner.LOOKBACK_DAYS] days of `UsageStatsManager`
 * events and reduces them to foreground sessions, classifying each package into
 * a [RoutineCategory] (task H1).
 *
 * `null` when usage access is not granted: [RoutineEngine] then skips the
 * app-routine and wake-hour learning instead of inventing empty data. Only the
 * reduced sessions leave this class; nothing about them is logged.
 */
class RoutineUsageCollector(private val context: Context) {

    fun collect(
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
        lookbackDays: Int = RoutineLearner.LOOKBACK_DAYS,
    ): List<RoutineUsageSession>? {
        if (!isUsageAccessGranted(context)) return null
        val manager = context.getSystemService(Context.USAGE_STATS_SERVICE)
            as? UsageStatsManager ?: return null

        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val startMillis = today.minusDays((lookbackDays - 1).toLong())
            .atStartOfDay(zone).toInstant().toEpochMilli()
        val events = runCatching { readEvents(manager, startMillis, nowMillis) }.getOrNull()
            ?: return null

        return sessionsFrom(events, nowMillis)
    }

    /** Maps a package to the routine category the learner stores. */
    fun categoryOf(packageName: String): RoutineCategory {
        val appCategory = runCatching {
            context.packageManager.getApplicationInfo(packageName, 0).category
        }.getOrDefault(ApplicationInfo.CATEGORY_UNDEFINED)
        return RoutineCategoryClassifier.classify(packageName, appCategory)
    }

    /** Launch intent for "Abrir" on an app routine; null when not launchable. */
    fun launchIntentFor(packageName: String) = runCatching {
        context.packageManager.getLaunchIntentForPackage(packageName)
    }.getOrNull()

    /** Label for the suggestion copy fallback; never logs the package. */
    fun labelFor(packageName: String): String? = runCatching {
        val pm = context.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()

    private fun readEvents(
        manager: UsageStatsManager,
        startMillis: Long,
        endMillis: Long,
    ): List<UsageEvent> {
        val raw = manager.queryEvents(startMillis, endMillis) ?: return emptyList()
        val event = UsageEvents.Event()
        val events = mutableListOf<UsageEvent>()
        while (raw.hasNextEvent()) {
            raw.getNextEvent(event)
            val type = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> UsageEventType.FOREGROUND
                UsageEvents.Event.ACTIVITY_PAUSED,
                UsageEvents.Event.ACTIVITY_STOPPED -> UsageEventType.BACKGROUND
                else -> null
            } ?: continue
            val packageName = event.packageName ?: continue
            events += UsageEvent(packageName, type, event.timeStamp)
        }
        return events
    }

    private companion object {
        const val TAG = "RoutineUsage"
        const val MAX_SESSION_MINUTES = 8L * 60L
    }

    /**
     * Pairs foreground/background transitions into sessions, closing an open
     * interval at [nowMillis]. A session longer than [MAX_SESSION_MINUTES] is
     * clipped: a phone left on one screen all night is not "usage" the owner
     * wants a routine out of.
     */
    private fun sessionsFrom(events: List<UsageEvent>, nowMillis: Long): List<RoutineUsageSession> {
        val relevant = events.filter { it.packageName.isNotBlank() }.sortedBy { it.timestampMillis }
        val sessions = mutableListOf<RoutineUsageSession>()
        var openPackage: String? = null
        var openSince = 0L

        fun closeOpen(atMillis: Long) {
            val pkg = openPackage ?: return
            val end = atMillis.coerceIn(openSince, openSince + MAX_SESSION_MINUTES * 60_000L)
            val duration = end - openSince
            if (duration > 0) {
                sessions += RoutineUsageSession(pkg, openSince, duration)
            }
            openPackage = null
        }

        for (event in relevant) {
            when (event.type) {
                UsageEventType.FOREGROUND -> {
                    if (openPackage == event.packageName) continue
                    closeOpen(event.timestampMillis)
                    openPackage = event.packageName
                    openSince = event.timestampMillis
                }
                UsageEventType.BACKGROUND -> {
                    if (openPackage == event.packageName) closeOpen(event.timestampMillis)
                }
            }
        }
        closeOpen(nowMillis)
        return sessions
    }
}
