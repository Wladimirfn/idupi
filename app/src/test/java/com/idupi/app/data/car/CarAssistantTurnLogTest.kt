package com.idupi.app.data.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CarAssistantTurnLogTest {

    @Test
    fun `turn line carries fixed source outcome char count and elapsed time`() {
        assertEquals(
            "car assistant: source=pc outcome=answer chars=42 elapsedMs=3980",
            CarAssistantTurnLog.line(
                source = CarAssistantTurnSource.PC,
                outcome = CarAssistantTurnOutcome.ANSWER,
                chars = 42,
                elapsedMs = 3_980L,
            ),
        )
        assertEquals(
            "car assistant: source=pc outcome=timeout chars=48 elapsedMs=90000",
            CarAssistantTurnLog.line(
                source = CarAssistantTurnSource.PC,
                outcome = CarAssistantTurnOutcome.TIMEOUT,
                chars = 48,
                elapsedMs = 90_000L,
            ),
        )
        assertEquals(
            "car assistant: source=local outcome=disabled chars=56 elapsedMs=12",
            CarAssistantTurnLog.line(
                source = CarAssistantTurnSource.LOCAL,
                outcome = CarAssistantTurnOutcome.DISABLED,
                chars = 56,
                elapsedMs = 12L,
            ),
        )
    }

    @Test
    fun `negative values are clamped and no owner text can appear`() {
        val line = CarAssistantTurnLog.line(
            source = CarAssistantTurnSource.DETERMINISTIC,
            outcome = CarAssistantTurnOutcome.EMPTY,
            chars = -3,
            elapsedMs = -5L,
        )
        assertEquals(
            "car assistant: source=deterministic outcome=empty chars=0 elapsedMs=0",
            line,
        )
        assertFalse(line.contains("resumen"))
        assertFalse(line.contains("estado de mi auto"))
    }

    @Test
    fun `every token matches the owner's vocabulary`() {
        assertEquals(
            listOf("deterministic", "local-info", "direct", "pc", "local"),
            CarAssistantTurnSource.entries.map { it.token },
        )
        assertEquals(
            listOf("answer", "timeout", "unreachable", "failed", "disabled", "empty"),
            CarAssistantTurnOutcome.entries.map { it.token },
        )
    }
}
