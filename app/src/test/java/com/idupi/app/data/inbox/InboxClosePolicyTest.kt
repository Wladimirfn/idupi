package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import org.junit.Assert.assertEquals
import org.junit.Test

/** T8: Abrir/Responder closes every open item of the conversation, not one. */
class InboxClosePolicyTest {

    private fun item(
        id: String,
        app: String = "whatsapp",
        conversation: String = "Ana",
        state: String = InboxItemState.OPEN,
        supersededBy: String? = null,
    ) = InboxItem(
        id = id,
        app = app,
        conversation = conversation,
        state = state,
        notificationKey = "key-$id",
        supersededBy = supersededBy,
    )

    @Test
    fun `every open item of the conversation is closed`() {
        val items = listOf(
            item("new"),
            item("old", supersededBy = "new"),
            item("other", conversation = "Beto"),
            item("closed", state = InboxItemState.HANDLED),
        )

        val closed = InboxClosePolicy.itemsToClose(items, "whatsapp|Ana")

        assertEquals(listOf("new", "old"), closed.map { it.id })
        assertEquals(listOf("other"), InboxClosePolicy.remaining(items, "whatsapp|Ana").map { it.id })
    }

    @Test
    fun `the same conversation name in another app is untouched`() {
        val items = listOf(
            item("wa", app = "whatsapp"),
            item("tg", app = "telegram"),
        )

        assertEquals(
            listOf("wa"),
            InboxClosePolicy.itemsToClose(items, "whatsapp|Ana").map { it.id },
        )
    }

    @Test
    fun `the conversation key is app and conversation`() {
        assertEquals("whatsapp|Ana", InboxClosePolicy.conversationKey(item("a")))
    }
}
