package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxConversationNormalizerTest {

    @Test
    fun `strips bidi markers and trailing message counts from WhatsApp group titles`() {
        assertEquals(
            "Equipo/Dev",
            InboxConversationNormalizer.cleanConversation("\u200EEquipo/Dev (2 mensajes)"),
        )
        assertEquals(
            "Equipo/Dev",
            InboxConversationNormalizer.cleanConversation("\u200EEquipo/Dev (11 mensajes)"),
        )
        assertEquals(
            "Familia",
            InboxConversationNormalizer.cleanConversation("Familia (3 new messages)"),
        )
        assertEquals(
            "whatsapp|equipo/dev",
            InboxConversationNormalizer.matchKey("whatsapp", "\u200EEquipo/Dev (5 mensajes)"),
        )
        assertEquals(
            InboxConversationNormalizer.matchKey("whatsapp", "Equipo/Dev"),
            InboxConversationNormalizer.matchKey("whatsapp", "\u200EEquipo/Dev (2 mensajes)"),
        )
    }

    @Test
    fun `preserves real parenthetical names that are not unread counters`() {
        assertEquals("XTB (1.2.3)", InboxConversationNormalizer.cleanConversation("XTB (1.2.3)"))
        assertEquals("Grupo (Oficial)", InboxConversationNormalizer.cleanConversation("Grupo (Oficial)"))
    }

    @Test
    fun `detects aggregation-only titles such as LinkedIn message counters`() {
        assertTrue(InboxConversationNormalizer.isAggregationTitle("2 mensajes nuevos"))
        assertTrue(InboxConversationNormalizer.isAggregationTitle("3 new messages"))
        assertTrue(InboxConversationNormalizer.isAggregationTitle("5 mensajes"))
        assertFalse(InboxConversationNormalizer.isAggregationTitle("Juan Pérez"))
        assertFalse(InboxConversationNormalizer.isAggregationTitle("Equipo/Dev"))
    }

    @Test
    fun `latestRows stacks same group across WhatsApp count suffixes and computes real stackCount`() {
        val first = InboxItem(
            id = "local:1",
            app = "whatsapp",
            packageName = "com.whatsapp",
            sender = "Carlos",
            conversation = "Equipo/Dev",
            text = "Hola equipo",
            postedAt = "2026-11-30T10:00:00Z",
            notificationKey = "k1",
            isGroup = true,
        )
        val second = InboxItem(
            id = "local:2",
            app = "whatsapp",
            packageName = "com.whatsapp",
            sender = "Ana",
            conversation = "\u200EEquipo/Dev (2 mensajes)",
            text = "¿Nos juntamos a las 5?",
            postedAt = "2026-11-30T10:01:00Z",
            notificationKey = "k1",
            isGroup = true,
        )
        val third = InboxItem(
            id = "local:3",
            app = "whatsapp",
            packageName = "com.whatsapp",
            sender = "Beto",
            conversation = "\u200EEquipo/Dev (3 mensajes)",
            text = "Yo confirmo",
            postedAt = "2026-11-30T10:02:00Z",
            notificationKey = "k1",
            isGroup = true,
        )

        val rows = InboxAlertPolicy.latestRows(listOf(first, second, third))
        assertEquals(1, rows.size)
        assertEquals("Equipo/Dev", rows.single().conversation)
        assertEquals(3, rows.single().stackCount)
        assertEquals("Yo confirmo", rows.single().text)

        val rendered = InboxAlertPolicy.rowOf(rows.single(), hasReplyAction = true, stackedMessages = listOf(first, second, third))
        assertEquals("Equipo/Dev", rendered.title)
        assertEquals(3, rendered.stackCount)
        assertEquals("Carlos: Hola equipo\nAna: ¿Nos juntamos a las 5?\nBeto: Yo confirmo", rendered.summary)
    }

    @Test
    fun `deduplicatePreferRicher keeps server enriched copy over raw local capture`() {
        val local = InboxItem(
            id = "local:raw",
            app = "whatsapp",
            conversation = "Ana",
            sender = "Ana",
            text = "¿Vienes hoy?",
            notificationKey = "key-ana",
            status = InboxItemStatus.ANALYZING,
        ).let { it.copy(id = it.noticeIdentity()) }
        val server = InboxItem(
            id = "inb-1234567890ab",
            app = "whatsapp",
            conversation = "Ana",
            sender = "Ana",
            text = "¿Vienes hoy?",
            notificationKey = "key-ana",
            status = InboxItemStatus.READY,
            importance = InboxImportance.HIGH,
            summary = "Ana pregunta si vas hoy.",
            suggestedReply = "Sí, ahí llego a las 7.",
            stackCount = 2,
        )

        val rows = InboxAlertPolicy.latestRows(listOf(local, server))
        assertEquals(1, rows.size)
        assertEquals("inb-1234567890ab", rows.single().id)
        assertEquals("Ana pregunta si vas hoy.", rows.single().stackSummary)
        assertEquals("Sí, ahí llego a las 7.", rows.single().stackSuggestedReply)
        assertEquals(2, rows.single().stackCount)
    }

    @Test
    fun `new unanalyzed captures rank ahead of low priority notices`() {
        val low = InboxItem(
            id = "low-1",
            app = "gmail",
            conversation = "Newsletter",
            text = "Resumen semanal",
            status = InboxItemStatus.READY,
            importance = InboxImportance.LOW,
            receivedAt = "2026-11-30T12:00:00Z",
        )
        val fresh = InboxItem(
            id = "local:new",
            app = "whatsapp",
            conversation = "Ana",
            text = "Urgente, llámame",
            status = InboxItemStatus.ANALYZING,
            importance = null,
            postedAt = "2026-11-30T11:59:00Z",
        )
        val medium = InboxItem(
            id = "med-1",
            app = "whatsapp",
            conversation = "Carlos",
            text = "Revisar entrega",
            status = InboxItemStatus.READY,
            importance = InboxImportance.MEDIUM,
            receivedAt = "2026-11-30T11:58:00Z",
        )

        val ranked = InboxAlertPolicy.rank(listOf(low, fresh, medium))
        assertEquals(listOf("med-1", "local:new", "low-1"), ranked.map { it.id })
    }
}
