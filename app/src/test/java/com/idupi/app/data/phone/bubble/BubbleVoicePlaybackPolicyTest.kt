package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubbleVoicePlaybackPolicyTest {

    @Test
    fun `dictated finished turn speaks answer and defers follow-up mic for questions`() {
        val state = BubbleChatState(
            messages = listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "escribele a ana"),
                BubbleChatMessage(BubbleMessageRole.ANSWER, "¿Qué le quieres decir a Ana?"),
            ),
            phase = BubbleChatPhase.DONE,
        )

        val plan = BubbleVoicePlaybackPolicy.planTurnSpeech(
            previousPhase = BubbleChatPhase.RUNNING,
            state = state,
            origin = BubbleRequestOrigin.DICTATED,
            confirmActive = false,
            voiceApprovalActive = false,
        )

        assertNotNull(plan)
        assertEquals(1, plan!!.messageIndex)
        assertEquals("¿Qué le quieres decir a Ana?", plan.speechText)
        assertTrue(plan.followUpAfterTts)
    }

    @Test
    fun `dictated statement speaks without arming follow-up microphone`() {
        val state = BubbleChatState(
            messages = listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "prende la linterna"),
                BubbleChatMessage(BubbleMessageRole.ANSWER, "Listo, encendí la linterna."),
            ),
            phase = BubbleChatPhase.DONE,
        )

        val plan = BubbleVoicePlaybackPolicy.planTurnSpeech(
            previousPhase = BubbleChatPhase.RUNNING,
            state = state,
            origin = BubbleRequestOrigin.DICTATED,
            confirmActive = false,
            voiceApprovalActive = false,
        )

        assertNotNull(plan)
        assertEquals("Listo, encendí la linterna.", plan!!.speechText)
        assertFalse(plan.followUpAfterTts)
    }

    @Test
    fun `dictated failure speaks short error without follow-up`() {
        val state = BubbleChatState(
            messages = listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "prende el bluetooth"),
                BubbleChatMessage(BubbleMessageRole.ERROR, "El puente no está disponible."),
            ),
            phase = BubbleChatPhase.FAILED,
        )

        val plan = BubbleVoicePlaybackPolicy.planTurnSpeech(
            previousPhase = BubbleChatPhase.RUNNING,
            state = state,
            origin = BubbleRequestOrigin.DICTATED,
            confirmActive = false,
            voiceApprovalActive = false,
        )

        assertNotNull(plan)
        assertEquals("El puente no está disponible.", plan!!.speechText)
        assertFalse(plan.followUpAfterTts)
    }

    @Test
    fun `typed turns, repeated DONE emissions, and active approvals do not auto-speak`() {
        val state = BubbleChatState(
            messages = listOf(BubbleChatMessage(BubbleMessageRole.ANSWER, "Todo listo.")),
            phase = BubbleChatPhase.DONE,
        )

        assertNull(
            BubbleVoicePlaybackPolicy.planTurnSpeech(
                previousPhase = BubbleChatPhase.RUNNING,
                state = state,
                origin = BubbleRequestOrigin.TYPED,
                confirmActive = false,
                voiceApprovalActive = false,
            ),
        )
        assertNull(
            BubbleVoicePlaybackPolicy.planTurnSpeech(
                previousPhase = BubbleChatPhase.DONE,
                state = state,
                origin = BubbleRequestOrigin.DICTATED,
                confirmActive = false,
                voiceApprovalActive = false,
            ),
        )
        assertNull(
            BubbleVoicePlaybackPolicy.planTurnSpeech(
                previousPhase = BubbleChatPhase.RUNNING,
                state = state,
                origin = BubbleRequestOrigin.DICTATED,
                confirmActive = true,
                voiceApprovalActive = false,
            ),
        )
        assertNull(
            BubbleVoicePlaybackPolicy.planTurnSpeech(
                previousPhase = BubbleChatPhase.RUNNING,
                state = state,
                origin = BubbleRequestOrigin.DICTATED,
                confirmActive = false,
                voiceApprovalActive = true,
            ),
        )
    }

    @Test
    fun `sanitizeForSpeech strips markdown noise and caps oversized answers`() {
        val raw = "**Resumen:**\n- Brillo al `60%`\n- Revisa [Mapa](https://maps.google.com/abc)\nhttps://example.com/long"
        val cleaned = BubbleVoicePlaybackPolicy.sanitizeForSpeech(raw)

        assertFalse(cleaned.contains("*"))
        assertFalse(cleaned.contains("`"))
        assertFalse(cleaned.contains("https://"))
        assertTrue(cleaned.contains("Resumen:"))
        assertTrue(cleaned.contains("Brillo al 60%"))
        assertTrue(cleaned.contains("Mapa"))

        val huge = "Palabra ".repeat(400)
        val clipped = BubbleVoicePlaybackPolicy.sanitizeForSpeech(huge)
        assertTrue(clipped.length <= BubbleVoicePlaybackPolicy.MAX_SPOKEN_CHARS + 1)
    }

    @Test
    fun `toggleMessagePlayback stops active message and switches cleanly to another`() {
        val start = BubbleVoicePlaybackPolicy.toggleMessagePlayback(
            currentMode = BubbleTtsMode.IDLE,
            currentSpeakingIndex = null,
            tappedIndex = 2,
            messageText = "Hola **mundo**",
        )
        assertEquals(BubbleSpeakToggle.Speak(2, "Hola mundo."), start)

        val stop = BubbleVoicePlaybackPolicy.toggleMessagePlayback(
            currentMode = BubbleTtsMode.ANSWER,
            currentSpeakingIndex = 2,
            tappedIndex = 2,
            messageText = "Hola **mundo**",
        )
        assertEquals(BubbleSpeakToggle.Stop, stop)

        val switchToOther = BubbleVoicePlaybackPolicy.toggleMessagePlayback(
            currentMode = BubbleTtsMode.ANSWER,
            currentSpeakingIndex = 2,
            tappedIndex = 4,
            messageText = "Otra respuesta",
        )
        assertEquals(BubbleSpeakToggle.Speak(4, "Otra respuesta."), switchToOther)
    }
}
