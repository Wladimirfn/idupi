package com.idupi.app.data.routines

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Meal routine learning (task H1): the same 60% rule applied to the food log. */
class RoutineMealsTest {

    private val today = LocalDate.of(2026, 12, 5) // Saturday

    private fun weekdayMoments(count: Int, minuteOfDay: Int): List<RoutineMealMoment> =
        (1..25).map { today.minusDays(it.toLong()) }
            .filter { it.dayOfWeek.value <= 5 }
            .take(count)
            .map { RoutineMealMoment(it, minuteOfDay) }

    @Test
    fun `a meal logged most workdays is a routine`() {
        val windows = RoutineMeals.windows(weekdayMoments(10, 18 * 60), today)
        val window = windows.single { it.dayType == RoutineDayType.WORKDAY }
        assertEquals(18, window.startHour)
        assertEquals(RoutineCategory.FOOD, window.category)
    }

    @Test
    fun `a few scattered meals are not a routine`() {
        val windows = RoutineMeals.windows(weekdayMoments(3, 18 * 60), today)
        assertTrue(windows.isEmpty())
    }

    @Test
    fun `no moments yields no windows`() {
        assertTrue(RoutineMeals.windows(emptyList(), today).isEmpty())
    }
}
