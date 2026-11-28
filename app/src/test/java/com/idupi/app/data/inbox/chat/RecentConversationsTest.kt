package com.idupi.app.data.inbox.chat

import com.idupi.app.data.inbox.InboxSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Picker data for "Agregar chat" (polish round T1): durable chat titles and the
 * current-process session merge into app + chat rows, newest first, hiding the
 * conversations already silenced.
 */
class RecentConversationsTest {

    private fun titleRecord(
        app: String,
        title: String,
        lastSeenMillis: Long,
    ) = ChatTitleRecord(
        app = app,
        title = title,
        conversationKey = "$app|$title",
        lastSeenMillis = lastSeenMillis,
    )

    private fun sessionEntry(
        app: String,
        conversation: String,
        lastSeenMillis: Long,
    ) = InboxSession.Entry(
        notificationKey = "key-$app-$conversation",
        app = app,
        conversation = conversation,
        conversationKey = "$app|$conversation",
        sender = conversation,
        capturedAtMillis = lastSeenMillis,
        lastSeenMillis = lastSeenMillis,
        itemId = null,
    )

    @Test
    fun `titles and session merge with newest first`() {
        val recents = RecentConversations.merge(
            titles = listOf(
                titleRecord("telegram", "Grupo", 100L),
                titleRecord("whatsapp", "Equipo", 200L),
            ),
            session = listOf(
                sessionEntry("whatsapp", "Familia", 150L),
                // The listener re-captured "Equipo" after the title was stored.
                sessionEntry("whatsapp", "Equipo", 300L),
            ),
        )

        assertEquals(
            listOf("whatsapp|Equipo", "whatsapp|Familia", "telegram|Grupo"),
            recents.map { it.conversationKey }
        )
        assertEquals("Equipo", recents.first().title)
        assertEquals("WhatsApp", recents.first().appLabel)
        assertEquals(300L, recents.first().lastSeenMillis)
    }

    @Test
    fun `already silenced conversations are hidden`() {
        val recents = RecentConversations.merge(
            titles = listOf(
                titleRecord("whatsapp", "Equipo", 200L),
                titleRecord("telegram", "Grupo", 100L),
            ),
            silenced = setOf("whatsapp|Equipo"),
        )

        assertEquals(listOf("telegram|Grupo"), recents.map { it.conversationKey })
    }

    @Test
    fun `blank rows are dropped and the list is bounded`() {
        val recents = RecentConversations.merge(
            titles = listOf(
                titleRecord("whatsapp", "  ", 500L),
                titleRecord("telegram", "Grupo", 100L),
                titleRecord("whatsapp", "Equipo", 200L),
            ),
            limit = 1,
        )

        assertEquals(1, recents.size)
        assertEquals("whatsapp|Equipo", recents.first().conversationKey)
    }

    @Test
    fun `unknown apps keep their id as the label`() {
        val recents = RecentConversations.merge(
            titles = listOf(titleRecord("com.example.chat", "Ana", 1L)),
        )

        assertEquals("com.example.chat", recents.single().appLabel)
        assertTrue(recents.single().conversationKey.startsWith("com.example.chat|"))
    }
}
