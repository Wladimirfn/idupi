package com.idupi.app.data.inbox.quiet

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The lowered-channel ledger is the only way back after a restart. A corrupt
 * value must read as "nothing recorded" instead of crashing the listener.
 */
class QuietRecordsCodecTest {

    @Test
    fun `records round-trip through the stored JSON`() {
        val records = listOf(
            QuietChannelRecord("com.whatsapp", "messages", 4),
            QuietChannelRecord("com.google.android.gm", "mail", 5),
        )

        assertEquals(records, QuietRecordsCodec.decode(QuietRecordsCodec.encode(records)))
    }

    @Test
    fun `missing or corrupt values read as empty`() {
        assertEquals(emptyList<QuietChannelRecord>(), QuietRecordsCodec.decode(null))
        assertEquals(emptyList<QuietChannelRecord>(), QuietRecordsCodec.decode(""))
        assertEquals(emptyList<QuietChannelRecord>(), QuietRecordsCodec.decode("   "))
        assertEquals(emptyList<QuietChannelRecord>(), QuietRecordsCodec.decode("not-json"))
        assertEquals(emptyList<QuietChannelRecord>(), QuietRecordsCodec.decode("{}"))
        assertEquals(
            emptyList<QuietChannelRecord>(),
            QuietRecordsCodec.decode("""{"records":"broken"}"""),
        )
    }

    @Test
    fun `unknown fields are ignored for forward compatibility`() {
        val raw = """
            {"records":[{"packageName":"com.whatsapp","channelId":"messages",
            "originalImportance":4,"futureField":true}]}
        """.trimIndent()

        assertEquals(
            listOf(QuietChannelRecord("com.whatsapp", "messages", 4)),
            QuietRecordsCodec.decode(raw),
        )
    }

    @Test
    fun `records the helper would refuse are dropped on read`() {
        val raw = """
            {"records":[
              {"packageName":"com.whatsapp","channelId":"messages","originalImportance":4},
              {"packageName":"com.whatsapp","channelId":"zero","originalImportance":0},
              {"packageName":"com.whatsapp","channelId":"none","originalImportance":6},
              {"packageName":"","channelId":"blank","originalImportance":3},
              {"packageName":"com.whatsapp","channelId":"","originalImportance":3}
            ]}
        """.trimIndent()

        assertEquals(
            listOf(QuietChannelRecord("com.whatsapp", "messages", 4)),
            QuietRecordsCodec.decode(raw),
        )
    }

    @Test
    fun `the encoded value is a single portable string`() {
        val encoded = QuietRecordsCodec.encode(
            listOf(QuietChannelRecord("com.whatsapp", "messages", 3))
        )

        assertTrue(encoded.contains("\"packageName\":\"com.whatsapp\""))
        assertTrue(encoded.contains("\"channelId\":\"messages\""))
        assertTrue(encoded.contains("\"originalImportance\":3"))
    }
}
