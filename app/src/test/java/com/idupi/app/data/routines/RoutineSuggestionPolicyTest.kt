package com.idupi.app.data.routines

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Routine suggestion policy (task H1): each kind, the caps, the cooldowns, the
 * quiet hours and the dismissals, all without Android.
 */
class RoutineSuggestionPolicyTest {

    private val zone = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 12, 3) // Thursday, tomorrow is a workday

    private fun now(hour: Int, minute: Int = 0): LocalDateTime =
        LocalDateTime.of(today, java.time.LocalTime.of(hour, minute))

    private fun millisOf(time: LocalDateTime): Long = time.toInstant(zone).toEpochMilli()

    private fun input(
        at: LocalDateTime = now(10),
        learning: RoutineLearning = RoutineLearning(usualWakeMinuteOfDay = 7 * 60),
        mealWindows: List<RoutineWindow> = emptyList(),
        nextAlarmMinuteOfDay: Int? = null,
        nextAlarmIsTodayEvening: Boolean = false,
        projects: List<RoutineProjectActivity> = emptyList(),
    ): RoutineSuggestionInput = RoutineSuggestionInput(
        now = at,
        nowMillis = millisOf(at),
        zone = zone,
        learning = learning,
        mealWindows = mealWindows,
        nextAlarmMinuteOfDay = nextAlarmMinuteOfDay,
        nextAlarmIsTodayEvening = nextAlarmIsTodayEvening,
        projects = projects,
    )

    private fun gameWindow(startHour: Int = 20): RoutineWindow = RoutineWindow(
        category = RoutineCategory.GAMES,
        dayType = RoutineDayType.WORKDAY,
        startHour = startHour,
        endHour = startHour,
        dayFraction = 0.9,
        averageMinutes = 30,
        topPackage = "com.supercell.clash",
    )

    @Test
    fun `upcoming routine suggests ten to twenty minutes before the window`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)), usualWakeMinuteOfDay = 7 * 60)
        val suggestion = RoutineSuggestionPolicy.decide(
            input(at = now(19, 45), learning = learning),
            RoutineSuggestionState(),
        )
        assertNotNull(suggestion)
        assertEquals(RoutineSuggestionKind.UPCOMING_ROUTINE, suggestion!!.kind)
        assertEquals("Abrir", suggestion.actionLabel)
        assertEquals(RoutineAction.OpenApp("com.supercell.clash"), suggestion.action)
        assertEquals(
            "Sueles jugar a esta hora: ¿te dejo listo el juego?",
            suggestion.body,
        )
    }

    @Test
    fun `upcoming routine is silent too early or too late`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 30), learning = learning),
                RoutineSuggestionState(),
            ),
        )
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 55), learning = learning),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `weekend windows do not fire on workdays`() {
        val weekendWindow = gameWindow(20).copy(dayType = RoutineDayType.WEEKEND)
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 45), learning = RoutineLearning(windows = listOf(weekendWindow))),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `evening alarm fires when tomorrow is a workday and the alarm is missing`() {
        val suggestion = RoutineSuggestionPolicy.decide(
            input(at = now(21, 15), nextAlarmMinuteOfDay = null),
            RoutineSuggestionState(),
        )
        assertNotNull(suggestion)
        assertEquals(RoutineSuggestionKind.EVENING_ALARM, suggestion!!.kind)
        assertEquals(RoutineAction.SetAlarm(7, 0), suggestion.action)
        assertEquals(
            "Mañana no tienes alarma a tu hora de siempre (07:00). ¿La programo?",
            suggestion.body,
        )
    }

    @Test
    fun `evening alarm is silent when the morning alarm is fine`() {
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(21, 15), nextAlarmMinuteOfDay = 7 * 60),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `evening alarm fires when the alarm is later than usual or this evening`() {
        val late = RoutineSuggestionPolicy.decide(
            input(at = now(21, 15), nextAlarmMinuteOfDay = 9 * 60),
            RoutineSuggestionState(),
        )
        assertEquals(RoutineSuggestionKind.EVENING_ALARM, late!!.kind)

        val evening = RoutineSuggestionPolicy.decide(
            input(at = now(21, 15), nextAlarmMinuteOfDay = 21 * 60, nextAlarmIsTodayEvening = true),
            RoutineSuggestionState(),
        )
        assertEquals(RoutineSuggestionKind.EVENING_ALARM, evening!!.kind)
    }

    @Test
    fun `evening alarm before 21 or after 22 30 stays quiet`() {
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(20, 59), nextAlarmMinuteOfDay = null),
                RoutineSuggestionState(),
            ),
        )
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(22, 31), nextAlarmMinuteOfDay = null),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `evening alarm is silent when tomorrow is a weekend`() {
        val saturday = LocalDateTime.of(2026, 12, 5, 21, 15)
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = saturday, nextAlarmMinuteOfDay = null),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `meal routine fires around a learned meal hour`() {
        val meal = RoutineWindow(
            category = RoutineCategory.FOOD,
            dayType = RoutineDayType.WORKDAY,
            startHour = 18,
            endHour = 18,
            dayFraction = 0.8,
            averageMinutes = 0,
        )
        val suggestion = RoutineSuggestionPolicy.decide(
            input(at = now(17, 45), mealWindows = listOf(meal)),
            RoutineSuggestionState(),
        )
        assertNotNull(suggestion)
        assertEquals(RoutineSuggestionKind.MEAL_ROUTINE, suggestion!!.kind)
        assertEquals("Es hora del aperitivo: ¿te pido algo o te preparas algo?", suggestion.body)
    }

    @Test
    fun `unfinished work fires when a project was idle two to six hours today`() {
        val at = now(15)
        val project = RoutineProjectActivity(
            ptyId = "pty-7",
            projectName = "IDUPI",
            lastActiveMillis = millisOf(now(12)),
        )
        val suggestion = RoutineSuggestionPolicy.decide(
            input(at = at, projects = listOf(project)),
            RoutineSuggestionState(),
        )
        assertNotNull(suggestion)
        assertEquals(RoutineSuggestionKind.UNFINISHED_WORK, suggestion!!.kind)
        assertEquals(RoutineAction.OpenProject("pty-7"), suggestion.action)
        assertEquals("Dejaste a medias el trabajo en «IDUPI». ¿Lo retomamos?", suggestion.body)
    }

    @Test
    fun `unfinished work ignores projects active too recently or too long ago`() {
        val at = now(15)
        val recent = RoutineProjectActivity("pty-1", "IDUPI", millisOf(now(14)))
        val stale = RoutineProjectActivity("pty-2", "Óptico", millisOf(now(8)))
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = at, projects = listOf(recent, stale)),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `quiet hours never suggest`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(7)), usualWakeMinuteOfDay = 7 * 60)
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(7, 45), learning = learning),
                RoutineSuggestionState(),
            ),
        )
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(23, 0), learning = learning),
                RoutineSuggestionState(),
            ),
        )
    }

    @Test
    fun `at most one suggestion per pass`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        val meal = RoutineWindow(RoutineCategory.FOOD, RoutineDayType.WORKDAY, 20, 20, 0.9, 0)
        val suggestion = RoutineSuggestionPolicy.decide(
            input(at = now(19, 45), learning = learning, mealWindows = listOf(meal)),
            RoutineSuggestionState(),
        )
        assertNotNull(suggestion)
        // The app routine wins over the meal in the same slot.
        assertEquals(RoutineSuggestionKind.UPCOMING_ROUTINE, suggestion!!.kind)
    }

    @Test
    fun `three per day cap and two hour gap`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        val capped = RoutineSuggestionState(countByDay = mapOf(today.toString() to 3))
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 45), learning = learning),
                capped,
            ),
        )

        val tooSoon = RoutineSuggestionState(
            lastSuggestionAtMillis = millisOf(now(19, 45)) - 60 * 60 * 1000L,
        )
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 45), learning = learning),
                tooSoon,
            ),
        )
    }

    @Test
    fun `per-kind cooldown of one day`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        val state = RoutineSuggestionState(
            lastSuggestionByKind = mapOf(
                RoutineSuggestionKind.UPCOMING_ROUTINE.token to millisOf(now(19, 45)) - 60 * 60 * 1000L,
            ),
        )
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 45), learning = learning),
                state,
            ),
        )
    }

    @Test
    fun `a dismissed kind stays quiet for seven days`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        val at = now(19, 45)
        val dismissed = RoutineSuggestionPolicy.dismiss(
            RoutineSuggestionState(),
            RoutineSuggestionKind.UPCOMING_ROUTINE,
            millisOf(at),
        )
        assertNull(
            RoutineSuggestionPolicy.decide(input(at = at, learning = learning), dismissed),
        )
        // After seven days the kind is allowed again.
        val later = now(19, 45).plusDays(8)
        assertNotNull(
            RoutineSuggestionPolicy.decide(input(at = later, learning = learning), dismissed),
        )
    }

    @Test
    fun `disabled suggestions never decide`() {
        val learning = RoutineLearning(windows = listOf(gameWindow(20)))
        assertNull(
            RoutineSuggestionPolicy.decide(
                input(at = now(19, 45), learning = learning),
                RoutineSuggestionState(enabled = false),
            ),
        )
    }

    @Test
    fun `markSuggested records the kind, the count and the body`() {
        val suggestion = RoutineSuggestion(
            kind = RoutineSuggestionKind.MEAL_ROUTINE,
            title = "Es la hora",
            body = "cuerpo",
            atMillis = millisOf(now(17, 45)),
        )
        val next = RoutineSuggestionPolicy.markSuggested(
            RoutineSuggestionState(),
            suggestion,
            now(17, 45),
            millisOf(now(17, 45)),
        )
        assertEquals(1, next.countByDay[today.toString()])
        assertEquals(
            millisOf(now(17, 45)),
            next.lastSuggestionByKind[RoutineSuggestionKind.MEAL_ROUTINE.token],
        )
        assertEquals("cuerpo", next.lastBody)
        assertFalse(next.lastKind.isBlank())
    }

    @Test
    fun `lastSuggestionVisible only returns a fresh suggestion`() {
        val state = RoutineSuggestionState(
            lastKind = RoutineSuggestionKind.MEAL_ROUTINE.token,
            lastBody = "cuerpo",
            lastDecisionAtMillis = millisOf(now(10)),
        )
        val visible = RoutineSuggestionPolicy.lastSuggestionVisible(state, millisOf(now(11)))
        assertNotNull(visible)
        assertNull(RoutineSuggestionPolicy.lastSuggestionVisible(state, millisOf(now(10).plusDays(2))))
    }
}
