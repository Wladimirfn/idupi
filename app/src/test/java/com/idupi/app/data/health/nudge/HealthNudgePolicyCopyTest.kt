package com.idupi.app.data.health.nudge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** Heart-rate nudges must not imply the owner should measure a pulse manually. */
class HealthNudgePolicyCopyTest {

    @Test
    fun `missing heart rate asks to sync the health app`() {
        val today = LocalDate.of(2026, 12, 17)
        val days = listOf(
            HealthNudgeDay(date = today.minusDays(2), heartRateBpm = 70),
            HealthNudgeDay(date = today.minusDays(1)),
            HealthNudgeDay(date = today),
        )

        val decision = HealthNudgePolicy.decide(
            days = days,
            now = LocalDateTime.of(2026, 12, 17, 12, 0),
            nowMillis = 1_000_000L,
            state = HealthNudgeState(),
        )

        assertNotNull(decision)
        assertEquals(HealthNudgeKind.MISSING_HEART_RATE, decision!!.kind)
        assertTrue(decision.body.contains("sincroniza"))
        assertFalse(decision.body.contains("mide tu pulso"))
    }
}
