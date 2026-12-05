package com.idupi.app.data.inbox

import com.idupi.app.domain.model.BubbleAlertLevel
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.InboxItemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Navi bubble selection and row state (notification-flow T3): level/type
 * qualification, one row per conversation, badge count and row actions.
 */
class InboxAlertPolicyTest {

    private fun item(
        id: String,
        app: String = "whatsapp",
        conversation: String = "Ana",
        sender: String = "Ana",
        text: String = "Hola",
        summary: String = "",
        suggestedReply: String = "",
        importance: String? = InboxImportance.HIGH,
        status: String = InboxItemStatus.READY,
        state: String = InboxItemState.OPEN,
        promotion: Boolean = false,
        isGroup: Boolean = false,
        supersededBy: String? = null,
        stackCount: Int = 1,
        receivedAt: String = "2026-11-24T10:00:00Z",
    ) = InboxItem(
        id = id,
        app = app,
        packageName = if (app == "gmail") "com.google.android.gm" else "com.whatsapp",
        sender = sender,
        conversation = conversation,
        text = text,
        summary = summary,
        suggestedReply = suggestedReply,
        receivedAt = receivedAt,
        notificationKey = "key-$id",
        status = status,
        importance = importance,
        state = state,
        promotion = promotion,
        isGroup = isGroup,
        supersededBy = supersededBy,
        stackCount = stackCount,
    )

    @Test
    fun `high only accepts high importance`() {
        val high = item("high")
        val medium = item("medium", importance = InboxImportance.MEDIUM)

        assertTrue(InboxAlertPolicy.qualifies(high, BubbleAlertLevel.HIGH))
        assertFalse(InboxAlertPolicy.qualifies(medium, BubbleAlertLevel.HIGH))
    }

    @Test
    fun `the default level adds medium alerts and chat messages with a reply`() {
        val medium = item("medium", importance = InboxImportance.MEDIUM)
        val lowChatReply = item(
            "chat",
            importance = InboxImportance.LOW,
            suggestedReply = "Dale, lo veo",
        )
        val lowChatNoReply = item("noreply", importance = InboxImportance.LOW)
        val lowMailReply = item(
            "mail",
            app = "gmail",
            importance = InboxImportance.LOW,
            suggestedReply = "Gracias",
        )

        assertTrue(InboxAlertPolicy.qualifies(medium, BubbleAlertLevel.MEDIUM_HIGH_MESSAGES))
        assertTrue(InboxAlertPolicy.qualifies(lowChatReply, BubbleAlertLevel.MEDIUM_HIGH_MESSAGES))
        assertFalse(
            InboxAlertPolicy.qualifies(lowChatNoReply, BubbleAlertLevel.MEDIUM_HIGH_MESSAGES)
        )
        assertFalse(
            InboxAlertPolicy.qualifies(lowMailReply, BubbleAlertLevel.MEDIUM_HIGH_MESSAGES)
        )
    }

    @Test
    fun `superseded closed promotions and non-ready items never qualify`() {
        val level = BubbleAlertLevel.MEDIUM_HIGH_MESSAGES

        assertFalse(InboxAlertPolicy.qualifies(item("a", supersededBy = "newer"), level))
        assertFalse(InboxAlertPolicy.qualifies(item("b", state = InboxItemState.HANDLED), level))
        assertFalse(InboxAlertPolicy.qualifies(item("c", promotion = true), level))
        assertFalse(
            InboxAlertPolicy.qualifies(
                item("d", status = InboxItemStatus.ANALYZING, importance = null),
                level,
            ),
        )
        assertFalse(InboxAlertPolicy.qualifies(item("e"), level, setOf("e")))
    }

    @Test
    fun `a silenced conversation never qualifies for the bubble`() {
        val item = item("silenced")

        assertTrue(InboxAlertPolicy.qualifies(item, BubbleAlertLevel.HIGH))
        assertFalse(
            InboxAlertPolicy.qualifies(
                item,
                BubbleAlertLevel.HIGH,
                isSilenced = { item -> inboxConversationKey(item.app, item.conversation) == "whatsapp|Ana" }
            )
        )
        assertEquals(
            emptyList<String>(),
            InboxAlertPolicy.select(
                listOf(item),
                BubbleAlertLevel.HIGH,
                isSilenced = { true }
            ).map { it.id }
        )
    }

    @Test
    fun `a VIP item always qualifies, even at high level and while analyzing`() {
        val analyzingLow = item(
            "vip",
            importance = null,
            status = InboxItemStatus.ANALYZING,
        )

        assertFalse(
            InboxAlertPolicy.qualifies(analyzingLow, BubbleAlertLevel.HIGH),
        )
        assertTrue(
            InboxAlertPolicy.qualifies(
                analyzingLow,
                BubbleAlertLevel.HIGH,
                isSilenced = { true },
                isVip = { true },
            ),
        )
        // A classified promotion still never alerts, not even for a VIP.
        assertFalse(
            InboxAlertPolicy.qualifies(
                item("promo", promotion = true),
                BubbleAlertLevel.MEDIUM_HIGH_MESSAGES,
                isVip = { true },
            ),
        )
    }

    @Test
    fun `one row per conversation keeps the newest item`() {
        val selected = InboxAlertPolicy.select(
            listOf(
                item("old", receivedAt = "2026-11-24T10:00:00Z"),
                item("new", receivedAt = "2026-11-24T11:00:00Z"),
                item("other", conversation = "Beto", receivedAt = "2026-11-24T09:00:00Z"),
            ),
            BubbleAlertLevel.MEDIUM_HIGH_MESSAGES,
        )

        assertEquals(listOf("new", "other"), selected.map { it.id })
    }

    @Test
    fun `the chip text carries the sender and the stack count`() {
        val chat = item("chat", stackCount = 3, summary = "Se puede bajar")
        val mail = item("mail", app = "gmail", stackCount = 2, summary = "Factura vencida")

        assertEquals("Ana · 3 mensajes: Se puede bajar", InboxAlertPolicy.chipText(chat))
        assertEquals("Factura vencida", InboxAlertPolicy.chipText(mail))
    }

    @Test
    fun `the badge counts pending alerts plus the F1 suggestion`() {
        val rows = listOf(
            InboxAlertPolicy.rowOf(item("a"), hasReplyAction = true),
            InboxAlertPolicy.rowOf(item("b"), hasReplyAction = true),
        )

        assertEquals(2, InboxAlertPolicy.badgeCount(rows, suggestion = false))
        assertEquals(3, InboxAlertPolicy.badgeCount(rows, suggestion = true))
    }

    @Test
    fun `row actions follow the live reply action and the row kind`() {
        val withReply = InboxAlertPolicy.rowOf(
            item("a", suggestedReply = "Dale"),
            hasReplyAction = true,
        )
        val withoutLive = InboxAlertPolicy.rowOf(
            item("b", suggestedReply = "Dale"),
            hasReplyAction = false,
        )
        val suggestion = InboxAlertPolicy.suggestionRow("Te paso el dato", "com.whatsapp")

        assertTrue(withReply.canRespond)
        assertTrue(withReply.canOpen)
        assertTrue(withReply.canCopy)
        assertFalse(withReply.canPaste)

        assertFalse(withoutLive.canRespond)
        assertTrue(withoutLive.canOpen)

        assertEquals(InboxAlertRowKind.SUGGESTION, suggestion.kind)
        assertFalse(suggestion.canRespond)
        assertFalse(suggestion.canOpen)
        assertTrue(suggestion.canCopy)
        assertTrue(suggestion.canPaste)
    }

    @Test
    fun `a group row uses the conversation name`() {
        val row = InboxAlertPolicy.rowOf(
            item("a", conversation = "Equipo", sender = "Beto", isGroup = true),
            hasReplyAction = true,
        )

        assertEquals("Equipo", row.title)
    }
}
