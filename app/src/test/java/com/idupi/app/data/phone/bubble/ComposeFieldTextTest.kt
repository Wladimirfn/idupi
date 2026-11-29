package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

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
    fun `real typed text is kept`() {
        assertEquals("hola", ComposeFieldText.typed(text = "hola", hint = "Mensaje", showingHint = false))
    }

    @Test
    fun `no hint and no text is empty`() {
        assertEquals("", ComposeFieldText.typed(text = null, hint = null, showingHint = false))
    }
}
