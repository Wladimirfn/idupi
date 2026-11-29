package com.idupi.app.data.inbox.quiet

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietNoticeDedupeTest {

    @Test
    fun `a re-post of the same text does not ring again`() {
        val dedupe = QuietNoticeDedupe()
        assertTrue(dedupe.shouldAnnounce("whatsapp|Ana", "hola"))
        assertFalse(dedupe.shouldAnnounce("whatsapp|Ana", "hola"))
        assertFalse(dedupe.shouldAnnounce("whatsapp|Ana", " hola "))
    }

    @Test
    fun `a new message in the same conversation rings`() {
        val dedupe = QuietNoticeDedupe()
        assertTrue(dedupe.shouldAnnounce("whatsapp|Ana", "hola"))
        assertTrue(dedupe.shouldAnnounce("whatsapp|Ana", "estás?"))
    }

    @Test
    fun `conversations are independent and forget re-arms one`() {
        val dedupe = QuietNoticeDedupe()
        assertTrue(dedupe.shouldAnnounce("whatsapp|Ana", "hola"))
        assertTrue(dedupe.shouldAnnounce("whatsapp|Beto", "hola"))
        dedupe.forget("whatsapp|Ana")
        assertTrue(dedupe.shouldAnnounce("whatsapp|Ana", "hola"))
    }

    @Test
    fun `a blank conversation key never rings`() {
        assertFalse(QuietNoticeDedupe().shouldAnnounce("", "hola"))
    }
}
