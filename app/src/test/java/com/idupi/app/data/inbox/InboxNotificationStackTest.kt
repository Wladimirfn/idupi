package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxDigest
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One phone notification per conversation (notification-flow T2): stable id,
 * stack lines newest last, the digest summary as the body and the count in the
 * title.
 */
class InboxNotificationStackTest {

    private fun item(
        id: String,
        conversation: String = "Ana",
        sender: String = "Ana",
        text: String = "Hola",
        summary: String = "",
        suggestedReply: String = "",
        receivedAt: String = "2026-11-24T10:00:00Z",
        state: String = InboxItemState.OPEN,
        promotion: Boolean = false,
        isGroup: Boolean = false,
        stackCount: Int = 1,
        digest: InboxDigest? = null,
        digestSummary: String = "",
        digestSuggestedReply: String = "",
        digestImportance: String? = null,
    ) = InboxItem(
        id = id,
        app = "whatsapp",
        sender = sender,
        conversation = conversation,
        text = text,
        summary = summary,
        suggestedReply = suggestedReply,
        receivedAt = receivedAt,
        notificationKey = "key-$id",
        state = state,
        promotion = promotion,
        isGroup = isGroup,
        stackCount = stackCount,
        digest = digest,
        digestSummary = digestSummary,
        digestSuggestedReply = digestSuggestedReply,
        digestImportance = digestImportance
    )

    @Test
    fun `the notification id is stable per conversation`() {
        val first = InboxNotificationStack.notificationId("whatsapp|Ana")
        val second = InboxNotificationStack.notificationId("whatsapp|Ana")
        val other = InboxNotificationStack.notificationId("whatsapp|Beto")

        assertEquals(first, second)
        assertNotEquals(first, other)
        assertTrue(first > 0)
    }

    @Test
    fun `lines carry the stack oldest to newest and the title the count`() {
        val stack = InboxNotificationStack.build(
            listOf(
                item(
                    "new",
                    text = "Segundo",
                    summary = "Segundo resumen",
                    receivedAt = "2026-11-24T11:00:00Z"
                ),
                item(
                    "old",
                    text = "Primero",
                    summary = "Primer resumen",
                    receivedAt = "2026-11-24T10:00:00Z"
                )
            )
        )

        requireNotNull(stack)
        assertEquals("Ana · 2 mensajes", stack.title)
        assertEquals("Segundo resumen", stack.text)
        assertEquals(
            listOf("Ana: Primer resumen", "Ana: Segundo resumen"),
            stack.lines
        )
        assertEquals(2, stack.count)
    }

    @Test
    fun `one message uses the singular title`() {
        val stack = InboxNotificationStack.build(listOf(item("only")))

        requireNotNull(stack)
        assertEquals("Ana · 1 mensaje", stack.title)
        assertEquals(1, stack.count)
    }

    @Test
    fun `the server stack count wins when it is larger than the local list`() {
        val stack = InboxNotificationStack.build(
            listOf(
                item("a", receivedAt = "2026-11-24T10:00:00Z"),
                item("b", stackCount = 5, receivedAt = "2026-11-24T11:00:00Z")
            )
        )

        requireNotNull(stack)
        assertEquals("Ana · 5 mensajes", stack.title)
    }

    @Test
    fun `the attached digest provides the body and the ready reply`() {
        val stack = InboxNotificationStack.build(
            listOf(
                item(
                    "a",
                    summary = "Resumen del mensaje",
                    suggestedReply = "Respuesta del mensaje",
                    digest = InboxDigest(
                        summary = "Resumen de la conversación",
                        suggestedReply = "Respuesta para todo el chat",
                        importance = "high"
                    )
                )
            )
        )

        requireNotNull(stack)
        assertEquals("Resumen de la conversación", stack.text)
        assertEquals("Respuesta para todo el chat", stack.suggestedReply)
    }

    @Test
    fun `flat digest fields are read when the server does not nest them`() {
        val stack = InboxNotificationStack.build(
            listOf(
                item(
                    "a",
                    digestSummary = "Resumen plano",
                    digestSuggestedReply = "Respuesta plana",
                    digestImportance = "medium"
                )
            )
        )

        requireNotNull(stack)
        assertEquals("Resumen plano", stack.text)
        assertEquals("Respuesta plana", stack.suggestedReply)
    }

    @Test
    fun `a long line is clipped with an ellipsis`() {
        val long = "x".repeat(InboxNotificationStack.MAX_LINE_CHARS + 40)
        val stack = InboxNotificationStack.build(listOf(item("a", text = long)))

        requireNotNull(stack)
        val line = stack.lines.single()
        assertTrue(line.length <= InboxNotificationStack.MAX_LINE_CHARS)
        assertTrue(line.endsWith("…"))
    }

    @Test
    fun `only the newest lines are kept and the newest stays last`() {
        val items = (0 until InboxNotificationStack.MAX_LINES + 2).map { index ->
            item(
                "m$index",
                text = "Mensaje $index",
                receivedAt = "2026-11-24T1${index}:00:00Z"
            )
        }
        val stack = InboxNotificationStack.build(items.reversed())

        requireNotNull(stack)
        assertEquals(InboxNotificationStack.MAX_LINES, stack.lines.size)
        assertEquals("Ana: Mensaje ${items.lastIndex}", stack.lines.last())
    }

    @Test
    fun `groups keep the group name and are flagged`() {
        val stack = InboxNotificationStack.build(
            listOf(
                item(
                    "a",
                    conversation = "Equipo",
                    sender = "Ana",
                    isGroup = true,
                    receivedAt = "2026-11-24T10:00:00Z"
                ),
                item(
                    "b",
                    conversation = "Equipo",
                    sender = "Beto",
                    isGroup = true,
                    receivedAt = "2026-11-24T11:00:00Z"
                )
            )
        )

        requireNotNull(stack)
        assertTrue(stack.isGroup)
        assertEquals("Equipo · 2 mensajes", stack.title)
        assertEquals("Beto", stack.lines.last().substringBefore(":"))
    }

    @Test
    fun `closed and promotion items never enter the stack`() {
        val open = item("open")
        val closed = item("closed", state = InboxItemState.HANDLED)
        val promo = item("promo", promotion = true)
        val grouped = InboxNotificationStack.byConversation(listOf(open, closed, promo))

        assertEquals(listOf("open"), grouped.values.flatten().map { it.id })
        val stack = InboxNotificationStack.build(listOf(closed, promo))
        assertEquals(null, stack)
    }

    @Test
    fun `a 1-to-1 chat is not a group`() {
        val stack = InboxNotificationStack.build(listOf(item("a")))

        requireNotNull(stack)
        assertFalse(stack.isGroup)
    }
}
