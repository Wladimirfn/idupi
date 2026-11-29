package com.idupi.app.data.inbox.chat

import com.idupi.app.data.phone.contacts.ContactMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Bounded chat-title source (agent direct actions T3): a title seen again
 * replaces its row, the oldest fall off, and the source feeds the contact
 * matcher as `chats`.
 */
class ChatTitleIndexTest {

    private fun record(app: String, title: String, at: Long) =
        ChatTitleRecord(app, title, "$app|$title", at)

    @Test
    fun `a captured title becomes a chats candidate`() {
        val records = ChatTitleIndex.record(emptyList(), "whatsapp", "Mi Canchonini Amada 🥰❤️", 10)

        assertEquals(1, records.size)
        assertEquals("whatsapp|Mi Canchonini Amada 🥰❤️", records[0].conversationKey)
        assertEquals(
            listOf("Mi Canchonini Amada 🥰❤️"),
            ChatTitleIndex.candidates(records).map { it.name },
        )
        assertEquals(
            setOf(ContactMatcher.SOURCE_CHATS),
            ChatTitleIndex.candidates(records).single().sources,
        )
    }

    @Test
    fun `a title seen again replaces its row and moves to the front`() {
        val first = ChatTitleIndex.record(emptyList(), "whatsapp", "Ana", 10)
        val second = ChatTitleIndex.record(first, "whatsapp", "Luis", 20)
        val again = ChatTitleIndex.record(second, "whatsapp", "Ana", 30)

        assertEquals(2, again.size)
        assertEquals("Ana", again[0].title)
        assertEquals(30L, again[0].lastSeenMillis)
        assertEquals("Luis", again[1].title)
    }

    @Test
    fun `the same title in two apps is two conversations`() {
        val first = ChatTitleIndex.record(emptyList(), "whatsapp", "Ana", 10)
        val second = ChatTitleIndex.record(first, "telegram", "Ana", 20)

        assertEquals(2, second.size)
        assertEquals(setOf("whatsapp|Ana", "telegram|Ana"), second.map { it.conversationKey }.toSet())
    }

    @Test
    fun `the oldest titles fall off the bound`() {
        var records = emptyList<ChatTitleRecord>()
        repeat(5) { index ->
            records = ChatTitleIndex.record(records, "whatsapp", "Chat $index", index.toLong(), max = 3)
        }

        assertEquals(3, records.size)
        assertEquals(listOf("Chat 4", "Chat 3", "Chat 2"), records.map { it.title })
    }

    @Test
    fun `blank titles and apps are ignored`() {
        assertEquals(
            emptyList<ChatTitleRecord>(),
            ChatTitleIndex.record(emptyList(), "  ", "Ana", 10),
        )
        assertEquals(
            emptyList<ChatTitleRecord>(),
            ChatTitleIndex.record(emptyList(), "whatsapp", "   ", 10),
        )
    }

    @Test
    fun `the codec round-trips and rejects corrupt values`() {
        val records = listOf(record("whatsapp", "Ana", 10), record("gmail", "Factura", 20))

        assertEquals(
            records.sortedByDescending { it.lastSeenMillis },
            ChatTitleCodec.decode(ChatTitleCodec.encode(records)),
        )
        assertEquals(emptyList<ChatTitleRecord>(), ChatTitleCodec.decode(null))
        assertEquals(emptyList<ChatTitleRecord>(), ChatTitleCodec.decode("not-json"))
        assertEquals(emptyList<ChatTitleRecord>(), ChatTitleCodec.decode("{}"))

        val invalid = """
            {"titles":[
              {"app":"whatsapp","title":"Ana","conversationKey":"whatsapp|Ana","lastSeenMillis":10},
              {"app":"","title":"X","conversationKey":"|X","lastSeenMillis":20}
            ]}
        """.trimIndent()
        assertEquals(1, ChatTitleCodec.decode(invalid).size)
    }

    @Test
    fun `a title is matchable with the same tolerant rules`() {
        val records = ChatTitleIndex.record(emptyList(), "whatsapp", "Mi Canchonini Amada", 10)
        val resolution = ContactMatcher.resolve(
            "mi cachonin llamada",
            ChatTitleIndex.candidates(records),
        )

        assertTrue(resolution.match?.name == "Mi Canchonini Amada")
    }
}
