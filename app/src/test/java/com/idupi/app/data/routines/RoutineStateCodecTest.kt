package com.idupi.app.data.routines

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** State codec (task H1): round trip and legacy/default loads. */
class RoutineStateCodecTest {

    @Test
    fun `round trip keeps every field`() {
        val state = RoutineSuggestionState(
            enabled = false,
            lastSuggestionAtMillis = 123L,
            lastSuggestionByKind = mapOf(RoutineSuggestionKind.MEAL_ROUTINE.token to 456L),
            countByDay = mapOf("2026-12-03" to 2),
            dismissedUntilByKind = mapOf(RoutineSuggestionKind.UPCOMING_ROUTINE.token to 789L),
            lastKind = RoutineSuggestionKind.EVENING_ALARM.token,
            lastBody = "cuerpo",
            lastDecisionAtMillis = 321L,
        )
        val decoded = RoutineStateCodec.decode(RoutineStateCodec.encode(state))
        assertEquals(state, decoded)
    }

    @Test
    fun `missing and corrupt values load the defaults with suggestions on`() {
        val empty = RoutineStateCodec.decode(null)
        assertTrue(empty.enabled)
        assertTrue(empty.lastSuggestionByKind.isEmpty())
        assertTrue(empty.countByDay.isEmpty())

        assertEquals(empty, RoutineStateCodec.decode(""))
        assertEquals(empty, RoutineStateCodec.decode("{not json"))
    }

    @Test
    fun `a legacy object with unknown keys and no fields still loads`() {
        val legacy = RoutineStateCodec.decode("""{"oldKey":"x"}""")
        assertTrue(legacy.enabled)
        assertNull(legacy.lastSuggestionAtMillis)
    }
}
