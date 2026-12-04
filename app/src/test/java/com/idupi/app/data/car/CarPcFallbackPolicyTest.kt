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
    fun `a slow pc answers with the timeout line and never loads the local model`() {
        assertEquals(
            CarPcNextAction.Speak("Tu PC no respondió a tiempo. Inténtalo de nuevo."),
            CarPcFallbackPolicy.nextAction(CarPcTurnOutcome.TimedOut),
        )
        assertEquals(
            "Tu PC no respondió a tiempo. Inténtalo de nuevo.",
            CarPcFallbackPolicy.TIMEOUT_REPLY,
        )
    }
}
