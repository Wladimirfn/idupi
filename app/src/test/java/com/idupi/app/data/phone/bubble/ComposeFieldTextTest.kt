package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Compose-field emptiness (polish round T2): every app that kept its
 * placeholder as real text when the suggestion was pasted.
 */
class ComposeFieldTextTest {

    @Test
    fun `a field showing its hint counts as empty`() {
        assertEquals("", ComposeFieldText.typed(text = "Mensaje", hint = "Mensaje", showingHint = true))
    }

    @Test
    fun `text equal to the hint counts as empty even without the flag`() {
        assertEquals("", ComposeFieldText.typed(text = "Mensaje", hint = "Mensaje", showingHint = false))
    }

    @Test
    fun `whatsapp message placeholder is empty without a hint`() {
        assertEquals("", ComposeFieldText.typed(text = "Mensaje", hint = null, showingHint = false))
    }

    @Test
    fun `instagram placeholder with an ellipsis is empty`() {
        assertEquals("", ComposeFieldText.typed(text = "Mensaje…", hint = null, showingHint = false))
        assertEquals("", ComposeFieldText.typed(text = "Mensaje...", hint = null, showingHint = false))
    }

    @Test
    fun `messenger aa placeholder is empty`() {
        assertEquals("", ComposeFieldText.typed(text = "Aa", hint = null, showingHint = false))
    }

    @Test
    fun `gmail responder content description makes the field empty`() {
        assertEquals(
            "",
            ComposeFieldText.typed(
                text = "Responder",
                hint = null,
                showingHint = false,
                contentDescription = "Responder",
            )
        )
        assertEquals("", ComposeFieldText.typed(text = "Responder", hint = null, showingHint = false))
    }

    @Test
    fun `known placeholders are empty even when no label matches`() {
        assertEquals("", ComposeFieldText.typed(text = "Escribe un mensaje", hint = null, showingHint = false))
        assertEquals("", ComposeFieldText.typed(text = "Type a message", hint = null, showingHint = false))
        assertEquals("", ComposeFieldText.typed(text = "Enviar mensaje…", hint = null, showingHint = false))
    }

    @Test
    fun `pane title and tooltip also identify a placeholder`() {
        assertEquals(
            "",
            ComposeFieldText.typed(
                text = "Escribir",
                hint = null,
                showingHint = false,
                paneTitle = "Escribir",
            )
        )
        assertEquals(
            "",
            ComposeFieldText.typed(
                text = "Escribir",
                hint = null,
                showingHint = false,
                tooltipText = "Escribir",
            )
        )
    }

    @Test
    fun `real typed text is kept`() {
        assertEquals("hola", ComposeFieldText.typed(text = "hola", hint = "Mensaje", showingHint = false))
    }

    @Test
    fun `no hint and no text is empty`() {
        assertEquals("", ComposeFieldText.typed(text = null, hint = null, showingHint = false))
    }

    @Test
    fun `an empty field receives only the suggestion`() {
        assertEquals("hola", ComposeFieldText.merge(currentTyped = "", addition = " hola "))
    }

    @Test
    fun `typed text is kept with one separating space`() {
        assertEquals("qué tal hola", ComposeFieldText.merge(currentTyped = "qué tal  ", addition = "hola"))
    }
}
