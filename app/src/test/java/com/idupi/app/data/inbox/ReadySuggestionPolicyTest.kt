package com.idupi.app.data.inbox

import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The shared "newest ready suggestion for this conversation" rule used by the
 * bubble row, Alertas "Abrir" and the listener's self-open path.
 */
class ReadySuggestionPolicyTest {

    private fun item(
        id: String,
        app: String = "whatsapp",
        packageName: String = "com.whatsapp",
        conversation: String = "Ana",
        status: String = InboxItemStatus.READY,
        reply: String = "",
        receivedAt: String = "2026-11-27T22:00:00Z",
        promotion: Boolean = false,
        supersededBy: String? = null,
    ) = InboxItem(
        id = id,
        app = app,
        packageName = packageName,
        conversation = conversation,
        status = status,
        suggestedReply = reply,
        receivedAt = receivedAt,
        promotion = promotion,
        supersededBy = supersededBy,
    )

    @Test
    fun `picks the newest ready item with a non-blank suggestion`() {
        val items = listOf(
            item("old", reply = "Vieja", receivedAt = "2026-11-27T21:00:00Z"),
            item("new", reply = "Nueva", receivedAt = "2026-11-27T22:00:00Z"),
        )

        assertEquals("new", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
    }

    @Test
    fun `skips a newer blank suggestion and keeps the newest non-blank one`() {
        val items = listOf(
            item("older", reply = "Sí puedo", receivedAt = "2026-11-27T20:00:00Z"),
            item("newer", reply = "", receivedAt = "2026-11-27T22:00:00Z"),
        )

        assertEquals("older", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
    }

    @Test
    fun `skips superseded members even when they carry a suggestion`() {
        val items = listOf(
            item("old", reply = "Vieja", receivedAt = "2026-11-27T20:00:00Z"),
            item(
                "superseded",
                reply = "Cubierta",
                receivedAt = "2026-11-27T22:00:00Z",
                supersededBy = "new",
            ),
        )

        assertEquals("old", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
    }

    @Test
    fun `skips items that are not ready`() {
        val items = listOf(
            item("ready", reply = "Lista", receivedAt = "2026-11-27T20:00:00Z"),
            item(
                "analyzing",
                reply = "Todavía no",
                status = InboxItemStatus.ANALYZING,
                receivedAt = "2026-11-27T22:00:00Z",
            ),
            item(
                "failed",
                reply = "Falló",
                status = InboxItemStatus.FAILED,
                receivedAt = "2026-11-27T21:00:00Z",
            ),
        )

        assertEquals("ready", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
    }

    @Test
    fun `promotions are ineligible`() {
        val items = listOf(
            item("ready", reply = "Lista", receivedAt = "2026-11-27T20:00:00Z"),
            item(
                "promo",
                reply = "Oferta",
                receivedAt = "2026-11-27T22:00:00Z",
                promotion = true,
            ),
        )

        assertEquals("ready", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
        assertTrue(!ReadySuggestionPolicy.isEligible(items[1]))
    }

    @Test
    fun `mail is ineligible by preset id and by package name`() {
        val byId = item(
            "gmail-id",
            app = "gmail",
            packageName = "com.google.android.gm",
            reply = "Borrador",
        )
        val byPackage = item(
            "gmail-package",
            app = "com.foo.mail",
            packageName = "com.google.android.gm",
            reply = "Borrador",
        )

        assertNull(ReadySuggestionPolicy.newest(listOf(byId), "gmail", "Ana"))
        assertNull(ReadySuggestionPolicy.newest(listOf(byPackage), "com.foo.mail", "Ana"))
        assertTrue(!ReadySuggestionPolicy.isEligible(byId))
    }

    @Test
    fun `ignores other apps and conversations`() {
        val items = listOf(
            item("other-app", app = "telegram", packageName = "org.telegram.messenger", reply = "Otra"),
            item("other-chat", conversation = "Luis", reply = "Otro chat"),
            item("mine", reply = "Mía", receivedAt = "2026-11-27T20:00:00Z"),
        )

        assertEquals("mine", ReadySuggestionPolicy.newest(items, "whatsapp", "Ana")?.id)
    }

    @Test
    fun `returns null when nothing qualifies`() {
        val items = listOf(
            item("blank", reply = ""),
            item("analyzing", reply = "Casi", status = InboxItemStatus.ANALYZING),
            item("promo", reply = "Oferta", promotion = true),
        )

        assertNull(ReadySuggestionPolicy.newest(items, "whatsapp", "Ana"))
        assertNull(ReadySuggestionPolicy.newest(emptyList(), "whatsapp", "Ana"))
    }
}
