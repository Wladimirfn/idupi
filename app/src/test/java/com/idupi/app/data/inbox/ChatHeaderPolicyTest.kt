package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** T9/T10b: the chat header becomes the conversation, or null if unknown. */
class ChatHeaderPolicyTest {

    private fun candidate(
        id: String? = null,
        text: String? = null,
        topPx: Int = 100,
        visible: Boolean = true,
    ) = HeaderCandidate(id, text, topPx, visible)

    @Test
    fun `WhatsApp uses the known contact id`() {
        val conversation = ChatHeaderPolicy.conversationFor(
            appId = "whatsapp",
            candidates = listOf(
                candidate(id = "com.whatsapp:id/conversation_contact_name", text = "Carlos"),
                candidate(text = "Chats", topPx = 20),
            ),
            screenHeightPx = 2_000,
        )

        assertEquals("Carlos", conversation)
    }

    @Test
    fun `Messenger uses the top band title`() {
        val conversation = ChatHeaderPolicy.conversationFor(
            appId = "messenger",
            candidates = listOf(
                candidate(text = "Ana", topPx = 120),
                candidate(text = "Un mensaje viejo", topPx = 1_500),
            ),
            screenHeightPx = 2_000,
        )

        assertEquals("Ana", conversation)
    }

    @Test
    fun `a title below the top band is not a conversation`() {
        val conversation = ChatHeaderPolicy.conversationFor(
            appId = "instagram",
            candidates = listOf(candidate(text = "Beto", topPx = 1_400)),
            screenHeightPx = 2_000,
        )

        assertNull(conversation)
    }

    @Test
    fun `chrome labels are never a conversation`() {
        val conversation = ChatHeaderPolicy.conversationFor(
            appId = "messenger",
            candidates = listOf(
                candidate(text = "Chats", topPx = 50),
                candidate(text = "Buscar", topPx = 90),
            ),
            screenHeightPx = 2_000,
        )

        assertNull(conversation)
    }

    @Test
    fun `an invisible or blank candidate is skipped`() {
        val conversation = ChatHeaderPolicy.conversationFor(
            appId = "whatsapp",
            candidates = listOf(
                candidate(
                    id = "com.whatsapp:id/conversation_contact_name",
                    text = "Carlos",
                    visible = false,
                ),
                candidate(text = "   ", topPx = 100),
                candidate(text = "Ana", topPx = 110),
            ),
            screenHeightPx = 2_000,
        )

        assertEquals("Ana", conversation)
    }
}
