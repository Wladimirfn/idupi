package com.idupi.app.data.routines

import com.idupi.app.data.health.meals.HealthMealEntry
import com.idupi.app.data.health.meals.HealthMealStore
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * Turns the local food log into the meal moments [RoutineMeals] learns from
 * (task H1). Read-only and Android-light: [HealthMealStore] is the only
 * dependency, so the resulting windows feed the pure policy.
 */
object RoutineMealReader {

    fun moments(entries: List<HealthMealEntry>, zone: ZoneId): List<RoutineMealMoment> =
        entries.mapNotNull { entry ->
            val time = Instant.ofEpochMilli(entry.atMillis).atZone(zone)
            RoutineMealMoment(time.toLocalDate(), time.hour * 60 + time.minute)
        }

    fun windows(
        entries: List<HealthMealEntry>,
        today: LocalDate,
        zone: ZoneId,
    ): List<RoutineWindow> = RoutineMeals.windows(moments(entries, zone), today)
}
