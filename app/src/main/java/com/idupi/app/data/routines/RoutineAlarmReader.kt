package com.idupi.app.data.routines

import android.app.AlarmManager
import android.content.Context
import java.time.Instant
import java.time.ZoneId

/** The next system alarm as the policy needs it. */
data class NextAlarm(
    val minuteOfDay: Int,
    val isTodayEvening: Boolean,
)

/**
 * Reads the phone's next alarm (`AlarmManager.getNextAlarmClock()`, task H1).
 * Null when no alarm is set or the platform refuses (no special permission is
 * required to read our own next alarm). Nothing is logged.
 */
class RoutineAlarmReader(private val context: Context) {

    fun nextAlarm(
        nowMillis: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): NextAlarm? = runCatching {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
            ?: return@runCatching null
        val clock = manager.nextAlarmClock ?: return@runCatching null
        val triggerMillis = clock.triggerTime
        if (triggerMillis <= nowMillis) return@runCatching null
        val trigger = Instant.ofEpochMilli(triggerMillis).atZone(zone)
        val now = Instant.ofEpochMilli(nowMillis).atZone(zone)
        NextAlarm(
            minuteOfDay = trigger.hour * 60 + trigger.minute,
            isTodayEvening = trigger.toLocalDate() == now.toLocalDate() && trigger.hour >= 18,
        )
    }.getOrNull()
}

/** Sets an alarm through the system clock app's intent (task H1 "Programar"). */
object RoutineAlarmIntent {

    fun intent(hour: Int, minute: Int): android.content.Intent =
        android.content.Intent(android.provider.AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(android.provider.AlarmClock.EXTRA_HOUR, hour)
            putExtra(android.provider.AlarmClock.EXTRA_MINUTES, minute)
            putExtra(android.provider.AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun label(hour: Int, minute: Int): String =
        String.format(java.util.Locale.US, "%02d:%02d", hour, minute)
}
