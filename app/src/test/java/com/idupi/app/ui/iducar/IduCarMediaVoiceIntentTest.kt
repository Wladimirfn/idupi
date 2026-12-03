package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMediaVoiceIntentTest {

    @Test
    fun `pon query en youtube`() {
        assertEquals(
            CarMediaVoiceIntent.Search(MediaSearchTarget.YOUTUBE, "despacito"),
            CarMediaVoiceIntentParser.parse("pon despacito en youtube"),
        )
    }

    @Test
    fun `reproduce query en youtube music`() {
        assertEquals(
            CarMediaVoiceIntent.Search(MediaSearchTarget.YOUTUBE_MUSIC, "bad bunny"),
            CarMediaVoiceIntentParser.parse("reproduce bad bunny en youtube music"),
        )
    }

    @Test
    fun `busca query en musica maps to youtube music`() {
        assertEquals(
            CarMediaVoiceIntent.Search(MediaSearchTarget.YOUTUBE_MUSIC, "lofi"),
            CarMediaVoiceIntentParser.parse("busca lofi en música"),
        )
    }

    @Test
    fun `transport commands`() {
        assertEquals(
            CarMediaVoiceIntent.Transport(WebMediaCommand.PAUSE),
            CarMediaVoiceIntentParser.parse("pausa"),
        )
        assertEquals(
            CarMediaVoiceIntent.Transport(WebMediaCommand.PLAY),
            CarMediaVoiceIntentParser.parse("sigue"),
        )
        assertEquals(
            CarMediaVoiceIntent.Transport(WebMediaCommand.PLAY),
            CarMediaVoiceIntentParser.parse("continúa"),
        )
        assertEquals(
            CarMediaVoiceIntent.Transport(WebMediaCommand.NEXT),
            CarMediaVoiceIntentParser.parse("siguiente"),
        )
        assertEquals(
            CarMediaVoiceIntent.Transport(WebMediaCommand.PREVIOUS),
            CarMediaVoiceIntentParser.parse("canción anterior"),
        )
    }

    @Test
    fun `unknown phrases stay with the assistant`() {
        assertNull(CarMediaVoiceIntentParser.parse("abre youtube"))
        assertNull(CarMediaVoiceIntentParser.parse("pon música"))
        assertNull(CarMediaVoiceIntentParser.parse("qué hora es"))
        assertNull(CarMediaVoiceIntentParser.parse(""))
    }

    @Test
    fun `search urls encode the query`() {
        val youtube = CarMediaVoiceIntentParser.searchUrl(MediaSearchTarget.YOUTUBE, "rock en español")
        assertTrue(youtube.startsWith("https://m.youtube.com/results?search_query="))
        assertTrue(youtube.contains("rock"))
        assertTrue(youtube.contains("espa%C3%B1ol"))

        val music = CarMediaVoiceIntentParser.searchUrl(MediaSearchTarget.YOUTUBE_MUSIC, "lofi")
        assertEquals("https://music.youtube.com/search?q=lofi", music)
    }
}
