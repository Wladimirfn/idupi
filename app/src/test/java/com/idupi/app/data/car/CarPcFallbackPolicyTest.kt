package com.idupi.app.data.car

import org.junit.Assert.assertEquals
import org.junit.Test

class CarPcFallbackPolicyTest {

    @Test
    fun `a pc answer is spoken as is`() {
        val action = CarPcFallbackPolicy.nextAction(
            CarPcTurnOutcome.Answer("Son las 10:30."),
        )
        assertEquals(CarPcNextAction.Speak("Son las 10:30."), action)
    }

    @Test
    fun `an unreachable pc falls back to the on device model`() {
        assertEquals(
            CarPcNextAction.AskOnDevice,
            CarPcFallbackPolicy.nextAction(CarPcTurnOutcome.Unreachable),
        )
    }

    @Test
    fun `a failed pc turn falls back to the on device model`() {
        assertEquals(
            CarPcNextAction.AskOnDevice,
            CarPcFallbackPolicy.nextAction(CarPcTurnOutcome.Failed),
        )
    }

    @Test
    fun `a stalled pc says it stopped answering and never loads the local model`() {
        assertEquals(
            CarPcNextAction.Speak("Tu PC dejó de responder. Inténtalo de nuevo."),
            CarPcFallbackPolicy.nextAction(
                CarPcTurnOutcome.TimedOut(CarPcTimeoutReason.STALLED),
            ),
        )
        assertEquals(
            "Tu PC dejó de responder. Inténtalo de nuevo.",
            CarPcFallbackPolicy.STALL_REPLY,
        )
    }

    @Test
    fun `an explicit budget expiry keeps the original timeout line`() {
        assertEquals(
            CarPcNextAction.Speak("Tu PC no respondió a tiempo. Inténtalo de nuevo."),
            CarPcFallbackPolicy.nextAction(
                CarPcTurnOutcome.TimedOut(CarPcTimeoutReason.BUDGET),
            ),
        )
        assertEquals(
            "Tu PC no respondió a tiempo. Inténtalo de nuevo.",
            CarPcFallbackPolicy.TIMEOUT_REPLY,
        )
    }

    @Test
    fun `the absolute cap also speaks the timeout line`() {
        assertEquals(
            CarPcNextAction.Speak(CarPcFallbackPolicy.TIMEOUT_REPLY),
            CarPcFallbackPolicy.nextAction(
                CarPcTurnOutcome.TimedOut(CarPcTimeoutReason.CAPPED),
            ),
        )
    }
}
