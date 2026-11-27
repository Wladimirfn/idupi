package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Test

/** Exact owner-facing instruction for the "open the conversation" turn. */
class AlertOpenPromptTest {

    @Test
    fun `the prompt names the conversation and the app exactly`() {
        assertEquals(
            "Abre la conversación «Gustavo» en WhatsApp y déjala abierta en pantalla. " +
                "No escribas nada.",
            AlertOpenPrompt.text(conversation = "Gustavo", appLabel = "WhatsApp"),
        )
    }

    @Test
    fun `blank values fall back to neutral words`() {
        assertEquals(
            "Abre la conversación «la conversación» en la app y déjala abierta en pantalla. " +
                "No escribas nada.",
            AlertOpenPrompt.text(conversation = "   ", appLabel = "  "),
        )
    }
}
