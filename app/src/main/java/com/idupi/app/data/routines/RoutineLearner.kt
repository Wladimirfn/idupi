package com.idupi.app.data.routines

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/** Workdays vs weekends: the two owner weeks the learner keeps apart. */
enum class RoutineDayType(val token: String) {
    WORKDAY("workday"),
    WEEKEND("weekend");

    companion object {
        fun of(date: LocalDate): RoutineDayType =
            if (date.dayOfWeek.value >= 6) WEEKEND else WORKDAY
    }
}

/** One foreground interval, already reduced to what the learner needs. */
data class RoutineUsageSession(
    val packageName: String,
    val startMillis: Long,
    val durationMillis: Long,
)

/**
 * A learned routine: one category used inside [startHour]..[endHour] on at
 * least [dayFraction] of the matching days, with the typical minutes and the
 * most used package so an action can open it. Times are owner-local hours.
 */
data class RoutineWindow(
    val category: RoutineCategory,
    val dayType: RoutineDayType,
    val startHour: Int,
    val endHour: Int,
    val dayFraction: Double,
    val averageMinutes: Int,
    val topPackage: String? = null,
)

data class RoutineLearning(
    val windows: List<RoutineWindow> = emptyList(),
    val usualWakeMinuteOfDay: Int? = null,
    val lookbackDays: Int = RoutineLearner.LOOKBACK_DAYS,
)

/**
 * Learns the owner's routines from the last [LOOKBACK_DAYS] days of app usage
 * (task H1). Pure and Android-free: the collector feeds sessions and a
 * classifier, the JVM tests pin every rule.
 *
 * A routine is a category whose usage appears in the same hour window on at
 * least [ROUTINE_DAY_FRACTION] of the matching days (workdays and weekends are
 * learned apart, so "juega los domingos" never becomes a workday routine).
 * Only aggregated per-day/per-hour histograms are built; raw sessions are used
 * to fill them and then dropped.
 */
object RoutineLearner {

    const val LOOKBACK_DAYS = 21
    const val ROUTINE_DAY_FRACTION = 0.6
    const val MIN_DAYS_PER_TYPE = 4
    const val MIN_AVERAGE_MINUTES = 5
    const val WAKE_MIN_SAMPLES = 3

    private const val HOUR_MILLIS = 60L * 60L * 1000L
    private const val MILLIS_PER_MINUTE = 60_000L

    fun learn(
        sessions: List<RoutineUsageSession>,
        nowMillis: Long,
        zone: ZoneId,
        categoryOf: (String) -> RoutineCategory,
        lookbackDays: Int = LOOKBACK_DAYS,
    ): RoutineLearning {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        val days = (lookbackDays - 1 downTo 0).map { today.minusDays(it.toLong()) }
        val allowed = days.toSet()

        val minutesByDay = HashMap<LocalDate, HashMap<RoutineCategory, LongArray>>()
        val minutesByPackage = HashMap<RoutineCategory, HashMap<String, Long>>()

        for (session in sessions) {
            if (session.packageName.isBlank() || session.durationMillis <= 0) continue
            val category = categoryOf(session.packageName)
            distribute(session, zone, allowed) { date, hour, minutes ->
                val byCategory = minutesByDay.getOrPut(date) { HashMap() }
                val hours = byCategory.getOrPut(category) { LongArray(24) }
                hours[hour] += minutes
            }
            val startDate = Instant.ofEpochMilli(session.startMillis).atZone(zone).toLocalDate()
            if (startDate in allowed) {
                val packages = minutesByPackage.getOrPut(category) { HashMap() }
                packages[session.packageName] =
                    (packages[session.packageName] ?: 0L) + session.durationMillis / MILLIS_PER_MINUTE
            }
        }

        val topPackage = minutesByPackage.mapValues { (_, packages) ->
            packages.maxByOrNull { it.value }?.key
        }

        val windows = mutableListOf<RoutineWindow>()
        for (dayType in RoutineDayType.entries) {
            val typeDays = days.filter { RoutineDayType.of(it) == dayType }
            if (typeDays.size < MIN_DAYS_PER_TYPE) continue
            for (category in RoutineCategory.entries) {
                assertRuns(
                    category = category,
                    dayType = dayType,
                    typeDays = typeDays,
                    minutesByDay = minutesByDay,
                    topPackage = topPackage[category],
                    sink = windows::add,
                )
            }
        }

        return RoutineLearning(
            windows = windows.sortedWith(
                compareBy({ it.dayType.ordinal }, { it.category.ordinal }, { it.startHour }),
            ),
            usualWakeMinuteOfDay = usualWakeMinuteOfDay(sessions, zone, allowed),
            lookbackDays = lookbackDays,
        )
    }

    private fun assertRuns(
        category: RoutineCategory,
        dayType: RoutineDayType,
        typeDays: List<LocalDate>,
        minutesByDay: Map<LocalDate, Map<RoutineCategory, LongArray>>,
        topPackage: String?,
        sink: (RoutineWindow) -> Unit,
    ) {
        val hourDays = IntArray(24)
        for (date in typeDays) {
            val hours = minutesByDay[date]?.get(category) ?: continue
            for (hour in 0 until 24) if (hours[hour] > 0) hourDays[hour] += 1
        }
        val fractions = DoubleArray(24) { hourDays[it].toDouble() / typeDays.size }
        var hour = 0
        while (hour < 24) {
            if (fractions[hour] < ROUTINE_DAY_FRACTION) {
                hour += 1
                continue
            }
            val start = hour
            while (hour < 24 && fractions[hour] >= ROUTINE_DAY_FRACTION) hour += 1
            val end = hour - 1
            var runFraction = 1.0
            for (h in start..end) runFraction = minOf(runFraction, fractions[h])
            val activeMinutes = typeDays.map { date ->
                val hours = minutesByDay[date]?.get(category)
                if (hours == null) 0L else (start..end).sumOf { hours[it] }
            }.filter { it > 0 }
            if (activeMinutes.isEmpty()) continue
            val average = (activeMinutes.sum() / activeMinutes.size).toInt()
            if (average < MIN_AVERAGE_MINUTES) continue
            sink(
                RoutineWindow(
                    category = category,
                    dayType = dayType,
                    startHour = start,
                    endHour = end,
                    dayFraction = runFraction,
                    averageMinutes = average,
                    topPackage = topPackage,
                ),
            )
        }
    }

    /**
     * Usual wake hour from the first usage of the morning (before noon): the
     * median minute of the first session of each day, or null with too little
     * history.
     */
    private fun usualWakeMinuteOfDay(
        sessions: List<RoutineUsageSession>,
        zone: ZoneId,
        allowed: Set<LocalDate>,
    ): Int? {
        val firstByDay = HashMap<LocalDate, Int>()
        for (session in sessions) {
            val time = Instant.ofEpochMilli(session.startMillis).atZone(zone)
            val date = time.toLocalDate()
            if (date !in allowed || time.hour >= 12) continue
            val minuteOfDay = time.hour * 60 + time.minute
            val current = firstByDay[date]
            if (current == null || minuteOfDay < current) firstByDay[date] = minuteOfDay
        }
        if (firstByDay.size < WAKE_MIN_SAMPLES) return null
        return median(firstByDay.values.toList()).toInt()
    }

    /** Splits one session across the hour buckets it touches (owner-local). */
    private fun distribute(
        session: RoutineUsageSession,
        zone: ZoneId,
        allowed: Set<LocalDate>,
        sink: (LocalDate, Int, Long) -> Unit,
    ) {
        val endMillis = session.startMillis + session.durationMillis
        var cursor = Instant.ofEpochMilli(session.startMillis).atZone(zone)
            .truncatedTo(ChronoUnit.HOURS)
        var guard = 0
        while (cursor.toInstant().toEpochMilli() < endMillis && guard < 96) {
            val hourStart = cursor.toInstant().toEpochMilli()
            val from = maxOf(hourStart, session.startMillis)
            val to = minOf(hourStart + HOUR_MILLIS, endMillis)
            if (to > from) {
                val date = cursor.toLocalDate()
                if (date in allowed) sink(date, cursor.hour, (to - from) / MILLIS_PER_MINUTE)
            }
            cursor = cursor.plusHours(1)
            guard += 1
        }
    }

    fun median(values: List<Int>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val middle = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[middle].toDouble()
        } else {
            (sorted[middle - 1] + sorted[middle]) / 2.0
        }
    }
}
