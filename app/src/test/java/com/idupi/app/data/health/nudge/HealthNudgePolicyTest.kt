package com.idupi.app.data.health.nudge

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Health nudge policy (task D1): the missing-data asks, the learned pattern,
 * quiet hours and the daily caps, all without Android.
 */
class HealthNudgePolicyTest {

    private val today = LocalDate.of(2026, 12, 5)
    private val now = LocalDateTime.of(2026, 12, 5, 10, 0)
    private val nowMillis = 1_796_500_800_000L

    /** One day [age] days before today. */
    private fun at(
        age: Int,
        steps: Int? = 1_000,
        weight: Double? = null,
        hourly: List<Int>? = null,
    ): HealthNudgeDay = HealthNudgeDay(
        date = today.minusDays(age.toLong()),
        steps = steps,
        weightKg = weight,
        hourlySteps = hourly,
    )

    private fun usualHourly(cumulative: Int = 2_000): List<Int> =
        MutableList(24) { 0 }.apply { this[9] = cumulative }

    private fun still(): List<Int> = MutableList(24) { 0 }

    @Test
    fun `weight missing three days asks once`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, weight = if (age == 3) 80.0 else null)
        }
        val decision = HealthNudgePolicy.decide(days, now, nowMillis, HealthNudgeState())

        assertNotNull(decision)
        assertEquals(HealthNudgeKind.MISSING_WEIGHT, decision!!.kind)
        assertEquals("Registrar peso", decision.actionLabel)
        assertEquals(
            "Hace 3 días que no registras tu peso. ¿Te subes a la báscula hoy?",
            decision.body,
        )
    }

    @Test
    fun `the same ask is not repeated within a day`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, weight = if (age == 3) 80.0 else null)
        }
        val state = HealthNudgeState(
            lastAskedByKind = mapOf(
                HealthNudgeKind.MISSING_WEIGHT.token to nowMillis - 60 * 60 * 1000L,
            ),
        )
        assertNull(HealthNudgePolicy.decide(days, now, nowMillis, state))
    }

    @Test
    fun `steps missing two days asks after the weight rule`() {
        val days = (0..13).map { age ->
            at(age, steps = if (age >= 2) 1_000 else null)
        }
        val decision = HealthNudgePolicy.decide(days, now, nowMillis, HealthNudgeState())

        assertNotNull(decision)
        assertEquals(HealthNudgeKind.MISSING_STEPS, decision!!.kind)
        assertEquals(
            "Hace 2 días que no registras tus pasos. " +
                "¿Revisas tu app de salud un momento?",
            decision.body,
        )
    }

    @Test
    fun `a metric the owner never tracked is not asked`() {
        val empty = (0..13).map { at(it, steps = null) }
        assertNull(HealthNudgePolicy.decide(empty, now, nowMillis, HealthNudgeState()))
    }

    @Test
    fun `pattern nudge fires when today is clearly below the usual and the owner is still`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, hourly = if (age == 0) still() else usualHourly())
        }
        val decision = HealthNudgePolicy.decide(days, now, nowMillis, HealthNudgeState())

        assertNotNull(decision)
        assertEquals(HealthNudgeKind.PATTERN_BREAK, decision!!.kind)
        assertEquals(
            "Es buen momento para caminar un poco: ¿vas por un café?",
            decision.body,
        )
    }

    @Test
    fun `pattern nudge is silent during quiet hours`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, hourly = if (age == 0) still() else usualHourly())
        }
        val quiet = LocalDateTime.of(2026, 12, 5, 23, 0)
        assertNull(HealthNudgePolicy.decide(days, quiet, nowMillis, HealthNudgeState()))
    }

    @Test
    fun `pattern nudge respects two per day and three hours apart`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, hourly = if (age == 0) still() else usualHourly())
        }
        val capped = HealthNudgeState(patternCountByDay = mapOf(today.toString() to 2))
        assertNull(HealthNudgePolicy.decide(days, now, nowMillis, capped))

        val tooSoon = HealthNudgeState(lastPatternAtMillis = nowMillis - 60 * 60 * 1000L)
        assertNull(HealthNudgePolicy.decide(days, now, nowMillis, tooSoon))
    }

    @Test
    fun `pattern nudge needs a real shortfall`() {
        val busyToday = MutableList(24) { 0 }.apply { this[9] = 1_500 }
        val days = (0..13).map { age ->
            at(age, steps = 1_000, hourly = if (age == 0) busyToday else usualHourly())
        }
        assertNull(HealthNudgePolicy.decide(days, now, nowMillis, HealthNudgeState()))
    }

    @Test
    fun `disabled reminders never decide`() {
        val days = (0..13).map { age ->
            at(age, steps = 1_000, weight = if (age == 3) 80.0 else null)
        }
        assertNull(
            HealthNudgePolicy.decide(days, now, nowMillis, HealthNudgeState(enabled = false)),
        )
    }

    @Test
    fun `markAsked records the ask and the pattern cap`() {
        val decision = HealthNudgeDecision(
            kind = HealthNudgeKind.PATTERN_BREAK,
            title = "Un respiro",
            body = "x",
            actionLabel = null,
            atMillis = nowMillis,
        )
        val next = HealthNudgePolicy.markAsked(HealthNudgeState(), decision, now, nowMillis)
        assertEquals(nowMillis, next.lastAskedByKind[HealthNudgeKind.PATTERN_BREAK.token])
        assertEquals(1, next.patternCountByDay[today.toString()])
        assertEquals(nowMillis, next.lastPatternAtMillis)
        assertEquals("x", next.lastBody)
    }

    @Test
    fun `median handles odd and even lists`() {
        assertEquals(3.0, HealthNudgePolicy.median(listOf(1, 3, 5)), 0.0001)
        assertEquals(4.0, HealthNudgePolicy.median(listOf(1, 3, 5, 7)), 0.0001)
    }
}
