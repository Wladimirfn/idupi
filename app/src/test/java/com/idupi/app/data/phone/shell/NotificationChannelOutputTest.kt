package com.idupi.app.data.phone.shell

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wire format of the helper's T7a channel actions: one TAB line per channel
 * (`id<TAB>name<TAB>importance<TAB>ringtone`) and the importance read back.
 */
class NotificationChannelOutputTest {

    private fun parsed(text: String): List<NotificationChannelInfo> {
        val result = NotificationChannelOutput.parseChannels(text)
        assertTrue("expected a parse, got $result", result is ChannelListParse.Parsed)
        return (result as ChannelListParse.Parsed).channels
    }

    private fun invalidLine(text: String): String {
        val result = NotificationChannelOutput.parseChannels(text)
        assertTrue("expected a failure, got $result", result is ChannelListParse.Invalid)
        return (result as ChannelListParse.Invalid).line
    }

    @Test
    fun `parses one TAB line per channel`() {
        assertEquals(
            listOf(
                NotificationChannelInfo(
                    id = "messages",
                    name = "Mensajes",
                    importance = 3,
                    ringtone = false,
                )
            ),
            parsed("messages\tMensajes\t3\t0"),
        )
    }

    @Test
    fun `parses several lines in order with the ringtone flag`() {
        assertEquals(
            listOf(
                NotificationChannelInfo("messages", "Mensajes", 4, false),
                NotificationChannelInfo("incoming_call", "Llamadas entrantes", 5, true),
                NotificationChannelInfo("voip", "VoIP", 2, true),
            ),
            parsed(
                "messages\tMensajes\t4\t0\n" +
                    "incoming_call\tLlamadas entrantes\t5\t1\n" +
                    "voip\tVoIP\t2\t1",
            ),
        )
    }

    @Test
    fun `keeps spaces in the name and accepts importance NONE while listing`() {
        assertEquals(
            listOf(NotificationChannelInfo("promo", "Ofertas y promociones", 0, false)),
            parsed("promo\tOfertas y promociones\t0\t0"),
        )
    }

    @Test
    fun `empty text means the package has no channels`() {
        assertEquals(emptyList<NotificationChannelInfo>(), parsed(""))
        assertEquals(emptyList<NotificationChannelInfo>(), parsed("   "))
        assertEquals(emptyList<NotificationChannelInfo>(), parsed("\n"))
    }

    @Test
    fun `rejects lines that do not have exactly four fields`() {
        assertEquals("messages\t3\t0", invalidLine("messages\t3\t0"))
        assertEquals("messages\tMensajes\t3\t0\t1", invalidLine("messages\tMensajes\t3\t0\t1"))
        assertEquals("no-tabs-at-all", invalidLine("no-tabs-at-all"))
    }

    @Test
    fun `rejects a bad importance or ringtone flag`() {
        assertEquals("messages\tMensajes\thigh\t0", invalidLine("messages\tMensajes\thigh\t0"))
        assertEquals("messages\tMensajes\t6\t0", invalidLine("messages\tMensajes\t6\t0"))
        assertEquals("messages\tMensajes\t-1\t0", invalidLine("messages\tMensajes\t-1\t0"))
        assertEquals("messages\tMensajes\t3\t2", invalidLine("messages\tMensajes\t3\t2"))
        assertEquals("messages\tMensajes\t3\tyes", invalidLine("messages\tMensajes\t3\tyes"))
    }

    @Test
    fun `rejects an empty channel id or a control character`() {
        assertEquals("\tMensajes\t3\t0", invalidLine("\tMensajes\t3\t0"))
        assertEquals("mes\u0001sages\tMensajes\t3\t0", invalidLine("mes\u0001sages\tMensajes\t3\t0"))
        // A TAB inside the id would be read as a fifth field.
        assertEquals("mes\tsages\tMensajes\t3\t0", invalidLine("mes\tsages\tMensajes\t3\t0"))
    }

    @Test
    fun `enforces the 200 character channel id limit`() {
        val exactly = "a".repeat(NotificationChannelOutput.MAX_CHANNEL_ID_CHARS)
        assertEquals(
            listOf(NotificationChannelInfo(exactly, "Mensajes", 3, false)),
            parsed("$exactly\tMensajes\t3\t0"),
        )
        val tooLong = "a".repeat(NotificationChannelOutput.MAX_CHANNEL_ID_CHARS + 1)
        assertEquals("$tooLong\tMensajes\t3\t0", invalidLine("$tooLong\tMensajes\t3\t0"))
    }

    @Test
    fun `parses the importance the helper read back`() {
        assertEquals(3, NotificationChannelOutput.parseImportance("3"))
        assertEquals(5, NotificationChannelOutput.parseImportance(" 5 "))
        assertEquals(0, NotificationChannelOutput.parseImportance("0"))
        assertEquals(null, NotificationChannelOutput.parseImportance("6"))
        assertEquals(null, NotificationChannelOutput.parseImportance("-1"))
        assertEquals(null, NotificationChannelOutput.parseImportance("none"))
        assertEquals(null, NotificationChannelOutput.parseImportance(""))
    }
}
