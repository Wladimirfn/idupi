package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T10b: only typing -> send tap -> cleared becomes a style sample. */
class ComposeSendPolicyTest {

    private fun type(state: ComposeTypingState, text: String, at: Long): ComposeTypingState =
        ComposeSendPolicy.onTextChanged(
            state = state,
            text = text,
            editable = true,
            password = false,
            nowMillis = at,
        ).state

    @Test
    fun `typing then send then cleared produces the sample`() {
        var state = type(ComposeTypingState(), "Nos vemos a las 5", at = 1_000)
        state = ComposeSendPolicy.onSendClicked(state, nowMillis = 1_200)

        val update = ComposeSendPolicy.onTextChanged(
            state = state,
            text = "",
            editable = true,
            password = false,
            nowMillis = 1_500,
        )

        assertEquals("Nos vemos a las 5", update.sentText)
        assertEquals("", update.state.lastText)
        assertNull(update.state.sendClickedAtMillis)
    }

    @Test
    fun `clearing the draft without sending produces nothing`() {
        val typed = type(ComposeTypingState(), "Borrador", at = 1_000)

        val update = ComposeSendPolicy.onTextChanged(
            state = typed,
            text = "",
            editable = true,
            password = false,
            nowMillis = 1_100,
        )

        assertNull(update.sentText)
        assertEquals("", update.state.lastText)
    }

    @Test
    fun `a send tap without text produces nothing`() {
        var state = ComposeSendPolicy.onSendClicked(ComposeTypingState(), nowMillis = 1_000)
        val update = ComposeSendPolicy.onTextChanged(
            state = state,
            text = "",
            editable = true,
            password = false,
            nowMillis = 1_100,
        )

        assertNull(update.sentText)
    }

    @Test
    fun `a send tap outside the window does not count`() {
        var state = type(ComposeTypingState(), "Tarde", at = 1_000)
        state = ComposeSendPolicy.onSendClicked(state, nowMillis = 1_100)

        val update = ComposeSendPolicy.onTextChanged(
            state = state,
            text = "",
            editable = true,
            password = false,
            nowMillis = 1_100 + ComposeSendPolicy.SEND_WINDOW_MILLIS + 1,
        )

        assertNull(update.sentText)
    }

    @Test
    fun `password and read-only fields are never captured`() {
        val password = ComposeSendPolicy.onTextChanged(
            state = ComposeTypingState(),
            text = "secreto",
            editable = true,
            password = true,
            nowMillis = 1_000,
        )
        val readOnly = ComposeSendPolicy.onTextChanged(
            state = ComposeTypingState(),
            text = "texto",
            editable = false,
            password = false,
            nowMillis = 1_000,
        )

        assertNull(password.sentText)
        assertEquals("", password.state.lastText)
        assertNull(readOnly.sentText)
        assertEquals("", readOnly.state.lastText)
    }

    @Test
    fun `send buttons are recognised by id or label`() {
        assertTrue(SendButtonMatcher.isSendButton("com.whatsapp:id/send", null, null))
        assertTrue(SendButtonMatcher.isSendButton(null, "Enviar", null))
        assertTrue(SendButtonMatcher.isSendButton(null, null, "Send"))
        assertTrue(SendButtonMatcher.isSendButton("com.facebook.orca:id/send_button", null, null))

        assertEquals(false, SendButtonMatcher.isSendButton("com.whatsapp:id/send_location", null, null))
        assertEquals(false, SendButtonMatcher.isSendButton(null, "Enviar ubicación", null))
    }
}
