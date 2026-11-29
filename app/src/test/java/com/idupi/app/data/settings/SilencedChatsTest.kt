package com.idupi.app.data.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * "Since" rules for silenced chats (polish round T1): new entries get the
 * moment they were silenced, known dates survive rewrites, and entries written
 * by an older build render honestly instead of inventing a date.
 */
class SilencedChatsTest {

    @Test
    fun `known dates are kept and new keys get the write moment`() {
        val since = SilencedChats.sinceFor(
            keys = setOf("whatsapp|Equipo", "telegram|Grupo"),
            stored = mapOf("whatsapp|Equipo" to 10L, "gone|Viejo" to 5L),
            nowMillis = 50L,
        )

        assertEquals(
            mapOf("whatsapp|Equipo" to 10L, "telegram|Grupo" to 50L),
            since
        )
    }

    @Test
    fun `removed keys drop their date`() {
        val since = SilencedChats.sinceFor(
            keys = setOf("telegram|Grupo"),
            stored = mapOf("whatsapp|Equipo" to 10L, "telegram|Grupo" to 20L),
            nowMillis = 50L,
        )

        assertEquals(mapOf("telegram|Grupo" to 20L), since)
    }

    @Test
    fun `a zero or missing date is rewritten`() {
        val since = SilencedChats.sinceFor(
            keys = setOf("whatsapp|Equipo"),
            stored = mapOf("whatsapp|Equipo" to 0L),
            nowMillis = 50L,
        )

        assertEquals(mapOf("whatsapp|Equipo" to 50L), since)
    }

    @Test
    fun `encode and decode round-trip the dates`() {
        val original = mapOf("whatsapp|Equipo" to 1_700_000_000_000L, "telegram|Grupo" to 2L)

        assertEquals(original, SilencedChats.decode(SilencedChats.encode(original)))
    }

    @Test
    fun `corrupt or missing json reads as no dates`() {
        assertEquals(emptyMap<String, Long>(), SilencedChats.decode(null))
        assertEquals(emptyMap<String, Long>(), SilencedChats.decode(""))
        assertEquals(emptyMap<String, Long>(), SilencedChats.decode("{not json"))
    }

    @Test
    fun `legacy entries render as antes instead of a fake date`() {
        assertEquals("Desde antes", SilencedChats.sinceLine(0L))
        assertTrue(SilencedChats.sinceLine(1_700_000_000_000L).startsWith("Desde el "))
    }
}
