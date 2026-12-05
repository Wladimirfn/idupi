package com.idupi.app.data.routines

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Routine learner (task H1): per-weekday-type × hour histograms, the 60%
 * threshold, the hour window and the wake hour. No Android.
 */
class RoutineLearnerTest {

    private val zone = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 12, 5) // Saturday
    private val nowMillis = LocalDateTime.of(2026, 12, 5, 12, 0).toInstant(zone).toEpochMilli()

    private fun at(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).toInstant(zone).toEpochMilli()

    private fun gameAt(date: LocalDate, hour: Int, minutes: Long = 30): RoutineUsageSession =
        RoutineUsageSession("com.supercell.clash", at(date, hour), minutes * 60_000L)

    private fun classify(packageName: String): RoutineCategory =
        RoutineCategoryClassifier.classify(packageName, RoutineAppCategories.UNDEFINED)

    private fun learn(sessions: List<RoutineUsageSession>): RoutineLearning =
        RoutineLearner.learn(sessions, nowMillis, zone, ::classify)

    /** The last [count] weekdays (Mon-Fri) before [today]. */
    private fun lastWeekdays(count: Int): List<LocalDate> =
        (1..25).map { today.minusDays(it.toLong()) }
            .filter { it.dayOfWeek.value <= 5 }
            .take(count)

    /** The last [count] weekend days before [today]. */
    private fun lastWeekendDays(count: Int): List<LocalDate> =
        (1..25).map { today.minusDays(it.toLong()) }
            .filter { it.dayOfWeek.value >= 6 }
            .take(count)

    @Test
    fun `a category every matching day is a routine window`() {
        val sessions = lastWeekdays(10).map { gameAt(it, 20) }
        val learning = learn(sessions)

        val window = learning.windows.single { it.category == RoutineCategory.GAMES }
        assertEquals(RoutineDayType.WORKDAY, window.dayType)
        assertEquals(20, window.startHour)
        assertEquals(20, window.endHour)
        assertTrue(window.dayFraction >= RoutineLearner.ROUTINE_DAY_FRACTION)
        assertEquals("com.supercell.clash", window.topPackage)
        assertTrue(learning.windows.none { it.dayType == RoutineDayType.WEEKEND })
    }

    @Test
    fun `below the sixty percent threshold is not a routine`() {
        val days = lastWeekdays(10)
        // Only 5 of 10 workdays: 50%, below 60%.
        val sessions = days.take(5).map { gameAt(it, 20) }
        assertTrue(learn(sessions).windows.none { it.category == RoutineCategory.GAMES })
    }

    @Test
    fun `weekdays and weekends are learned apart`() {
        val weekdaySessions = lastWeekdays(10).map { gameAt(it, 20) }
        val weekendSessions = lastWeekendDays(5).map { gameAt(it, 11) }
        val learning = learn(weekdaySessions + weekendSessions)

        val weekday = learning.windows.single {
            it.category == RoutineCategory.GAMES && it.dayType == RoutineDayType.WORKDAY
        }
        val weekend = learning.windows.single {
            it.category == RoutineCategory.GAMES && it.dayType == RoutineDayType.WEEKEND
        }
        assertEquals(20, weekday.startHour)
        assertEquals(11, weekend.startHour)
    }

    @Test
    fun `sessions outside the lookback window are ignored`() {
        val old = (22..40).map { today.minusDays(it.toLong()) }.filter { it.dayOfWeek.value <= 5 }
        val sessions = old.map { gameAt(it, 20) }
        assertTrue(learn(sessions).windows.isEmpty())
    }

    @Test
    fun `the average only counts days that used the category`() {
        val days = lastWeekdays(10)
        // 10 days at 20:00; the first 2 days also used it at 08:00 briefly.
        val sessions = days.map { gameAt(it, 20) } +
            days.take(2).map { gameAt(it, 8, minutes = 6) }
        val learning = learn(sessions)
        assertTrue(learning.windows.any { it.category == RoutineCategory.GAMES && it.startHour == 20 })
        // 08:00 on 2/10 days (20%) never reaches the threshold.
        assertTrue(learning.windows.none { it.startHour == 8 })
    }

    @Test
    fun `wake hour is the median of the first morning session`() {
        val days = lastWeekdays(6)
        val sessions = days.map { RoutineUsageSession("com.whatsapp", at(it, 7, 0), 60_000L) }
        val wake = learn(sessions).usualWakeMinuteOfDay
        assertEquals(7 * 60, wake)
    }

    @Test
    fun `wake hour needs enough samples`() {
        val sessions = lastWeekdays(2).map {
            RoutineUsageSession("com.whatsapp", at(it, 7, 0), 60_000L)
        }
        assertNull(learn(sessions).usualWakeMinuteOfDay)
    }

    @Test
    fun `a session crossing midnight is split across both hours`() {
        val start = today.minusDays(1).atTime(23, 40)
        val session = RoutineUsageSession("com.netflix", start.toInstant(zone).toEpochMilli(), 40 * 60_000L)
        val learning = learn(listOf(session))
        // 20 min at 23 and 20 min at 00: not a routine by itself, but no crash.
        assertTrue(learning.windows.none { it.category == RoutineCategory.VIDEO })
    }

    @Test
    fun `classifier prefers the allowlist and falls back to the framework category`() {
        assertEquals(
            RoutineCategory.FOOD,
            RoutineCategoryClassifier.classify("com.rappi.rappicorp", RoutineAppCategories.UNDEFINED),
        )
        assertEquals(
            RoutineCategory.GAMES,
            RoutineCategoryClassifier.classify("com.supercell.clash", RoutineAppCategories.AUDIO),
        )
        assertEquals(
            RoutineCategory.VIDEO,
            RoutineCategoryClassifier.classify("com.example.player", RoutineAppCategories.VIDEO),
        )
        assertEquals(
            RoutineCategory.OTHER,
            RoutineCategoryClassifier.classify("com.example.notes", RoutineAppCategories.UNDEFINED),
        )
    }
}
