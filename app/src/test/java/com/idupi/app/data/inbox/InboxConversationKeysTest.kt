package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Mapping from the server's `conversationKey` to the key the app registers its
 * reply actions and content intents under (alert actions T2). Only live keys
 * are returned, so a stale or ambiguous value never picks the wrong chat.
 */
class InboxConversationKeysTest {

    private val live = setOf("whatsapp|Gustavo", "messenger|Ana")

    @Test
    fun `an exact live key passes through`() {
        assertEquals("whatsapp|Gustavo", InboxConversationKeys.resolve("whatsapp|Gustavo", live))
    }

    @Test
    fun `the server digest key maps to the app key`() {
        assertEquals(
            "whatsapp|Gustavo",
            InboxConversationKeys.resolve("whatsapp\u0000Gustavo", live),
        )
    }

    @Test
    fun `padded keys are normalized`() {
        assertEquals(
            "whatsapp|Gustavo",
            InboxConversationKeys.resolve("  whatsapp | Gustavo  ", live),
        )
        assertEquals(
            "messenger|Ana",
            InboxConversationKeys.resolve(" messenger \u0000 Ana ", live),
        )
    }

    @Test
    fun `a bare conversation resolves only when one live key has it`() {
        assertEquals("messenger|Ana", InboxConversationKeys.resolve("Ana", live))

        val ambiguous = setOf("whatsapp|Ana", "messenger|Ana")
        assertNull(InboxConversationKeys.resolve("Ana", ambiguous))
    }

    @Test
    fun `unknown, blank and notification keys do not resolve`() {
        assertNull(InboxConversationKeys.resolve(null, live))
        assertNull(InboxConversationKeys.resolve("", live))
        assertNull(InboxConversationKeys.resolve("   ", live))
        assertNull(InboxConversationKeys.resolve("telegram|Luis", live))
        assertNull(
            InboxConversationKeys.resolve(
                "0|com.whatsapp|12345|null|10123",
                live,
            )
        )
    }

    @Test
    fun `split accepts both composite separators`() {
        assertEquals("whatsapp" to "Gustavo", InboxConversationKeys.split("whatsapp|Gustavo"))
        assertEquals("whatsapp" to "Gustavo", InboxConversationKeys.split("whatsapp\u0000Gustavo"))
        assertEquals("app" to "chat", InboxConversationKeys.split(" app | chat "))
    }

    @Test
    fun `split rejects bare names, notification keys and blanks`() {
        assertNull(InboxConversationKeys.split("Gustavo"))
        assertNull(InboxConversationKeys.split("0|com.whatsapp|12345|null|10123"))
        assertNull(InboxConversationKeys.split("|chat"))
        assertNull(InboxConversationKeys.split("app|"))
        assertNull(InboxConversationKeys.split(null))
    }
}
