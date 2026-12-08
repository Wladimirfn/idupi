package com.idupi.app.data.lan.androidtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Feature mask, key codes and launch mapping from the research notes. */
class TvRemoteTest {

    @Test
    fun `negotiation keeps only the implemented features`() {
        assertEquals(
            TvFeatures.PING or TvFeatures.KEY or TvFeatures.IME or TvFeatures.POWER or
                TvFeatures.VOLUME or TvFeatures.APP_LINK,
            TvFeatures.SUPPORTED,
        )
        assertEquals(TvFeatures.SUPPORTED, TvFeatures.negotiate(0xFFFF))
        assertEquals(0, TvFeatures.negotiate(TvFeatures.VOICE))
        // IME is advertised now (C4), but only when the TV offers it.
        assertEquals(TvFeatures.IME, TvFeatures.negotiate(TvFeatures.IME))
        assertEquals(0, TvFeatures.negotiate(TvFeatures.VOICE))
        val partial = TvFeatures.PING or TvFeatures.KEY or TvFeatures.APP_LINK
        assertEquals(partial, TvFeatures.negotiate(partial or TvFeatures.VOICE))
    }

    @Test
    fun `known launch names map to app links`() {
        assertEquals("https://www.youtube.com", TvRemoteApps.linkFor("YouTube"))
        assertEquals("https://www.netflix.com/title", TvRemoteApps.linkFor("netflix"))
        assertEquals("https://www.disneyplus.com", TvRemoteApps.linkFor("Disney+"))
        assertEquals("https://app.primevideo.com", TvRemoteApps.linkFor("Prime Video"))
        assertEquals("https://open.spotify.com", TvRemoteApps.linkFor("Spotify"))
        assertEquals(
            "https://www.youtube.com/results?search_query=idupi",
            TvRemoteApps.linkFor("https://www.youtube.com/results?search_query=idupi"),
        )
        assertNull(TvRemoteApps.linkFor("Plex"))
        assertEquals(5, TvRemoteApps.supportedNames.size)
    }

    @Test
    fun `key codes are the android keyevent codes from the notes`() {
        assertEquals(26, TvKeys.POWER)
        assertEquals(24, TvKeys.VOLUME_UP)
        assertEquals(25, TvKeys.VOLUME_DOWN)
        assertEquals(164, TvKeys.MUTE)
        assertEquals(3, TvKeys.HOME)
        assertEquals(4, TvKeys.BACK)
        assertEquals(19, TvKeys.UP)
        assertEquals(20, TvKeys.DOWN)
        assertEquals(21, TvKeys.LEFT)
        assertEquals(22, TvKeys.RIGHT)
        assertEquals(23, TvKeys.OK)
        assertEquals(85, TvKeys.PLAY_PAUSE)
        assertEquals(82, TvKeys.MENU)
        assertEquals(84, TvKeys.SEARCH)
    }
}
