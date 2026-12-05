package com.idupi.app.data.routines

import java.time.LocalDate

/** One logged meal reduced to its owner-local day and minute of day. */
data class RoutineMealMoment(val date: LocalDate, val minuteOfDay: Int)

/**
 * A meal routine learned from the local food log (task H1). Same rule as app
 * usage: the owner logs a meal in the same hour on at least 60% of the
 * matching days, so "es la hora del aperitivo" can fire even without a
 * delivery app. Workdays and weekends are kept apart like app routines.
 */
object RoutineMeals {

    const val MIN_DAYS = 4

    fun windows(
        moments: List<RoutineMealMoment>,
        today: LocalDate,
        lookbackDays: Int = RoutineLearner.LOOKBACK_DAYS,
    ): List<RoutineWindow> {
        if (moments.isEmpty()) return emptyList()
        val oldest = today.minusDays(lookbackDays - 1L)
        val fresh = moments.filter { !it.date.isBefore(oldest) && !it.date.isAfter(today) }
        if (fresh.isEmpty()) return emptyList()

        val result = mutableListOf<RoutineWindow>()
        for ((dayType, list) in fresh.groupBy { RoutineDayType.of(it.date) }) {
            val days = list.map { it.date }.toSet()
            if (days.size < MIN_DAYS) continue
            val hourDays = HashMap<Int, MutableSet<LocalDate>>()
            for (moment in list) {
                hourDays.getOrPut(moment.minuteOfDay / 60) { mutableSetOf() }.add(moment.date)
            }
            for ((hour, daySet) in hourDays) {
                val fraction = daySet.size.toDouble() / days.size
                if (fraction < RoutineLearner.ROUTINE_DAY_FRACTION) continue
                result += RoutineWindow(
                    category = RoutineCategory.FOOD,
                    dayType = dayType,
                    startHour = hour,
                    endHour = hour,
                    dayFraction = fraction,
                    averageMinutes = 0,
                    topPackage = null,
                )
            }
        }
        return result.sortedWith(compareBy({ it.dayType.ordinal }, { it.startHour }))
    }
}
