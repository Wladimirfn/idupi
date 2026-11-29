package com.idupi.app.data.inbox.quiet

import com.idupi.app.data.inbox.CapturedMessage
import com.idupi.app.data.inbox.InboxNotificationStack
import com.idupi.app.data.inbox.inboxConversationKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T7b notice keying: the quiet notice must use the SAME notification id as the
 * processed-alert stack, or the owner would get two notifications per
 * conversation.
 */
class QuietNoticePolicyTest {

    private fun captured(
        app: String = "whatsapp",
        packageName: String = "com.whatsapp",
        sender: String = "Ana",
        conversation: String = "Ana",
        text: String = "Hola, ¿cómo estás?",
        appLabel: String = "WhatsApp",
    ) = CapturedMessage(
        app = app,
        packageName = packageName,
        sender = sender,
        conversation = conversation,
        text = text,
        postedAt = "2026-11-27T23:00:00Z",
        notificationKey = "0|com.whatsapp|1|null|10",
        appLabel = appLabel,
    )

    @Test
    fun `the notice shares the conversation notification id`() {
        val notice = QuietNoticePolicy.build(captured())
        val key = inboxConversationKey("whatsapp", "Ana")

        assertEquals(key, notice.conversationKey)
        assertEquals(InboxNotificationStack.notificationId(key), notice.notificationId)
    }

    @Test
    fun `the same conversation always maps to the same notification`() {
        val first = QuietNoticePolicy.build(captured(text = "Primero"))
        val second = QuietNoticePolicy.build(captured(text = "Segundo"))

        assertEquals(first.notificationId, second.notificationId)
    }

    @Test
    fun `different conversations get different notifications`() {
        val ana = QuietNoticePolicy.build(captured(conversation = "Ana"))
        val luis = QuietNoticePolicy.build(captured(conversation = "Luis"))

        assertTrue(ana.notificationId != luis.notificationId)
    }

    @Test
    fun `the notice shows sender, text and app label`() {
        val notice = QuietNoticePolicy.build(captured())

        assertEquals("Ana", notice.title)
        assertEquals("Hola, ¿cómo estás?", notice.text)
        assertEquals("WhatsApp", notice.appLabel)
    }

    @Test
    fun `mail uses the sender and the captured subject text`() {
        val notice = QuietNoticePolicy.build(
            captured(
                app = "gmail",
                packageName = "com.google.android.gm",
                sender = "Banco",
                conversation = "Tu compra",
                text = "Asunto: Tu compra — Ya está disponible tu recibo",
                appLabel = "Gmail",
            )
        )

        assertEquals("Banco", notice.title)
        assertEquals("Asunto: Tu compra — Ya está disponible tu recibo", notice.text)
        assertEquals("Gmail", notice.appLabel)
        assertEquals(
            InboxNotificationStack.notificationId(inboxConversationKey("gmail", "Tu compra")),
            notice.notificationId,
        )
    }

    @Test
    fun `a blank sender falls back to the conversation then the app label`() {
        assertEquals("Ana", QuietNoticePolicy.build(captured(sender = "")).title)
        assertEquals(
            "Gmail",
            QuietNoticePolicy.build(
                captured(
                    app = "gmail",
                    sender = "",
                    conversation = "",
                    appLabel = "",
                )
            ).title,
        )
    }
}
