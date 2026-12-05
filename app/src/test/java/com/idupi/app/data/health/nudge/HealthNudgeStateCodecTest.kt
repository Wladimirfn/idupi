package com.idupi.app.data.health.nudge

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** State codec (task D1): round trip and legacy/default loads. */
class HealthNudgeStateCodecTest {

    @Test
    fun `round trip keeps every field`() {
        val state = HealthNudgeState(
            enabled = false,
            lastAskedByKind = mapOf(HealthNudgeKind.MISSING_WEIGHT.token to 123L),
            patternCountByDay = mapOf("2026-12-05" to 2),
            lastPatternAtMillis = 456L,
            lastBody = "cuerpo",
            lastKind = HealthNudgeKind.PATTERN_BREAK.token,
            lastDecisionAtMillis = 789L,
        )
        val decoded = HealthNudgeStateCodec.decode(HealthNudgeStateCodec.encode(state))
        assertEquals(state, decoded)
    }

    @Test
    fun `missing and corrupt values load the defaults with reminders on`() {
        val empty = HealthNudgeStateCodec.decode(null)
        assertTrue(empty.enabled)
        assertTrue(empty.lastAskedByKind.isEmpty())

        assertEquals(empty, HealthNudgeStateCodec.decode(""))
        assertEquals(empty, HealthNudgeStateCodec.decode("{not json"))
    }

    @Test
    fun `a legacy object with unknown keys and no fields still loads`() {
        val legacy = HealthNudgeStateCodec.decode("""{"oldKey":"x"}""")
        assertTrue(legacy.enabled)
        assertNull(legacy.lastPatternAtMillis)
    }
}
