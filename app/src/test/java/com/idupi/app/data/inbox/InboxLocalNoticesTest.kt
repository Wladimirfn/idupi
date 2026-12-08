package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InboxLocalNoticesTest {
    @Test
    fun `a capture is visible offline and stays visible after reopening the store`() = runTest {
        val storage = MemoryLocalNotices()
        InboxLocalNotices(storage).record(capture("first"))

        val restored = InboxLocalNotices(storage).load()
        assertEquals(listOf("first"), restored.items.map { it.text })
        assertEquals(InboxItemStatus.ANALYZING, restored.items.single().status)
    }

    @Test
    fun `server analysis enriches just the matching capture when Android reuses a key`() = runTest {
        val storage = MemoryLocalNotices()
        val notices = InboxLocalNotices(storage)
        notices.record(capture("first"))
        notices.record(capture("second"))
        val first = notices.load().items.first { it.text == "first" }
        val analyzed = remote("server-1", "first").copy(summary = "Summary")
        notices.reconcile(listOf(analyzed))

        val restored = InboxLocalNotices(storage).load()
        assertEquals(2, restored.merge(listOf(analyzed)).size)
        assertEquals(first.id, restored.items.first { it.text == "first" }.noticeIdentity())
        assertEquals("Summary", restored.items.first { it.text == "first" }.summary)
        assertEquals("", restored.items.first { it.text == "second" }.summary)
    }

    @Test
    fun `clear hides offline and unclassified notices and blocks stale scans and poll results`() =
        runTest {
            val storage = MemoryLocalNotices()
            val notices = InboxLocalNotices(storage)
            notices.record(capture("before"))
            val oldServer = remote("server-1", "before")
            val promo = remote("promo", "offer").copy(notificationKey = "other", promotion = true)
            notices.dismissAll(listOf(oldServer, promo))
            val restored = InboxLocalNotices(storage)
            assertFalse(restored.record(capture("before")))
            assertTrue(restored.record(capture("after")))
            restored.reconcile(listOf(oldServer, promo))

            assertEquals(listOf("after"), restored.load().merge(listOf(oldServer, promo)).map { it.text })
        }

    @Test
    fun `a failed durable write does not publish a notice for shade cancellation`() = runTest {
        val storage = MemoryLocalNotices()
        val notices = InboxLocalNotices(storage)
        storage.failWrites = true

        val recorded = runCatching { notices.record(capture("first")) }
        assertTrue(recorded.isFailure)
        assertTrue(notices.load().items.isEmpty())
    }

    @Test
    fun `an Android update with the same posted millisecond displays the latest captured text`() =
        runTest {
            val notices = InboxLocalNotices(MemoryLocalNotices())
            notices.record(capture("before"))
            notices.record(capture("after"))
            val firstServerCopy = remote("first", "before").copy(receivedAt = "2026-11-30T12:00:10Z")
            val rows = InboxAlertPolicy.latestRows(notices.reconcile(listOf(firstServerCopy)).items)

            assertEquals(listOf("after"), rows.map { it.text })
        }

    @Test
    fun `retry eligibility reads durable dismissals at cold start`() = runTest {
        val storage = MemoryLocalNotices()
        val notices = InboxLocalNotices(storage)
        val captured = capture("cleared")
        notices.record(captured)
        notices.dismissAll(emptyList())

        val cold = InboxLocalNotices(storage)
        assertFalse(cold.canUpload(PendingInboxUpload.from(captured, 0)))
        assertTrue(cold.canUpload(PendingInboxUpload.from(capture("new"), 0)))
    }

    @Test
    fun `dismissal of a captured conversation snapshot preserves a concurrent arrival`() = runTest {
        val notices = InboxLocalNotices(MemoryLocalNotices())
        notices.record(capture("first"))
        notices.record(capture("second"))
        val snapshot = notices.conversationItems("whatsapp|first")
        notices.record(capture("new"))
        notices.dismiss(snapshot)

        assertEquals(listOf("new"), notices.load().items.map { it.text })
    }

    @Test
    fun `agent importance ranks ahead of arrival time on both surfaces`() {
        val high = remote("high", "first").copy(importance = InboxImportance.HIGH)
        val medium = remote("medium", "second").copy(
            conversation = "second",
            importance = InboxImportance.MEDIUM,
            receivedAt = "2026-11-30T12:20:00Z",
        )
        assertEquals(listOf("high", "medium"), InboxAlertPolicy.rank(listOf(medium, high)).map { it.id })
        assertEquals(
            listOf("first", "second"),
            InboxConversationGroups.group(listOf(medium, high)).map { it.conversation },
        )
    }

    @Test
    fun `applyLocalAnalysis enriches still-local notices and yields to server reconciliation later`() = runTest {
        val storage = MemoryLocalNotices()
        val notices = InboxLocalNotices(storage)
        notices.record(capture("¿A qué hora llegas hoy?"))
        val localItem = notices.load().items.single()

        val enriched = notices.applyLocalAnalysis(
            itemId = localItem.id,
            summary = "Pregunta a qué hora llegas hoy.",
            importance = InboxImportance.HIGH,
            suggestedReply = "Llego tipo 8.",
        )
        assertTrue(enriched != null)
        val afterLocal = notices.load().items.single()
        assertEquals(InboxItemStatus.READY, afterLocal.status)
        assertEquals("Pregunta a qué hora llegas hoy.", afterLocal.summary)
        assertEquals(InboxImportance.HIGH, afterLocal.importance)
        assertEquals("Llego tipo 8.", afterLocal.suggestedReply)
        assertEquals(LOCAL_AI_CATEGORY, afterLocal.category)

        // When the PC reconnects, reconcile upgrades the local notice with server analysis...
        val serverItem = remote("server-99", "¿A qué hora llegas hoy?").copy(
            status = InboxItemStatus.READY,
            summary = "Resumen completo del servidor.",
            importance = InboxImportance.MEDIUM,
        )
        notices.reconcile(listOf(serverItem))
        assertEquals("Resumen completo del servidor.", notices.load().items.single().summary)

        // ...and a late local NPU write can never overwrite the server-reconciled item.
        val staleWrite = notices.applyLocalAnalysis(
            itemId = serverItem.id,
            summary = "Resumen viejo local",
            importance = InboxImportance.LOW,
            suggestedReply = "",
        )
        assertEquals(null, staleWrite)
        assertEquals("Resumen completo del servidor.", notices.load().items.single().summary)
    }

    @Test
    fun `the phone promotion flag survives reconciliation and merge`() = runTest {
        val notices = InboxLocalNotices(MemoryLocalNotices())
        notices.record(capture("offer").copy(promotion = true))
        val server = remote("server-1", "offer")

        val reconciled = notices.reconcile(listOf(server))

        assertTrue(reconciled.items.single().promotion)
        assertTrue(reconciled.merge(listOf(server)).single().promotion)
    }

    private fun capture(text: String) = CapturedMessage(
        app = "whatsapp",
        packageName = "com.whatsapp",
        sender = "First",
        conversation = "first",
        text = text,
        postedAt = "2026-11-30T12:00:00Z",
        notificationKey = "shared-key",
    )

    private fun remote(id: String, text: String) = InboxItem(
        id = id,
        app = "whatsapp",
        packageName = "com.whatsapp",
        conversation = "first",
        notificationKey = "shared-key",
        text = text,
    )

    private class MemoryLocalNotices : InboxLocalNoticeStorage {
        private var state = InboxLocalNoticeState()
        var failWrites = false

        override suspend fun read() = state

        override suspend fun write(state: InboxLocalNoticeState) {
            check(!failWrites)
            this.state = state
        }
    }
}
