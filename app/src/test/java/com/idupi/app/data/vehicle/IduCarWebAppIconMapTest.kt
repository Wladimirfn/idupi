package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarWebAppIconMapTest {

    @Test
    fun `youtube hosts map to the youtube package`() {
        assertEquals(
            IduCarWebAppIconMap.YOUTUBE,
            IduCarWebAppIconMap.nativePackageFor("https://m.youtube.com"),
        )
        assertEquals(
            IduCarWebAppIconMap.YOUTUBE,
            IduCarWebAppIconMap.nativePackageFor("https://www.youtube.com/watch?v=1"),
        )
    }

    @Test
    fun `youtube music is checked before youtube`() {
        assertEquals(
            IduCarWebAppIconMap.YOUTUBE_MUSIC,
            IduCarWebAppIconMap.nativePackageFor("https://music.youtube.com/"),
        )
    }

    @Test
    fun `google maps maps by host or by path`() {
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_MAPS,
            IduCarWebAppIconMap.nativePackageFor("https://www.google.com/maps"),
        )
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_MAPS,
            IduCarWebAppIconMap.nativePackageFor("https://google.com/maps/@1,2,3z"),
        )
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_MAPS,
            IduCarWebAppIconMap.nativePackageFor("https://maps.google.com/"),
        )
    }

    @Test
    fun `waze maps to the waze package`() {
        assertEquals(
            IduCarWebAppIconMap.WAZE,
            IduCarWebAppIconMap.nativePackageFor("https://www.waze.com/live-map"),
        )
    }

    @Test
    fun `google search maps the root and the search path`() {
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_SEARCH,
            IduCarWebAppIconMap.nativePackageFor("https://www.google.com"),
        )
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_SEARCH,
            IduCarWebAppIconMap.nativePackageFor("https://google.com/"),
        )
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_SEARCH,
            IduCarWebAppIconMap.nativePackageFor("https://www.google.com/search?q=idupi"),
        )
    }

    @Test
    fun `news maps to the magazines package, not search`() {
        assertEquals(
            IduCarWebAppIconMap.GOOGLE_NEWS,
            IduCarWebAppIconMap.nativePackageFor("https://news.google.com"),
        )
    }

    @Test
    fun `unknown, blank and invalid URLs have no native package`() {
        assertNull(IduCarWebAppIconMap.nativePackageFor("https://example.com"))
        assertNull(IduCarWebAppIconMap.nativePackageFor(""))
        assertNull(IduCarWebAppIconMap.nativePackageFor("not a url"))
        assertNull(IduCarWebAppIconMap.nativePackageFor("https://notyoutube.com"))
        assertNull(IduCarWebAppIconMap.nativePackageFor("https://google.com.evil.example/maps"))
    }

    @Test
    fun `rail labels are short for the paired rail button`() {
        val youtubeMusic = IduCarWebApps.BUILT_INS.first { it.id == "youtube_music" }
        val maps = IduCarWebApps.BUILT_INS.first { it.id == "maps_web" }
        assertEquals("YT Music", IduCarWebAppIconMap.railLabel(youtubeMusic))
        assertEquals("Maps", IduCarWebAppIconMap.railLabel(maps))
        assertEquals(
            "Mi sitio",
            IduCarWebAppIconMap.railLabel(
                CarWebApp(id = "custom-1", label = "Mi sitio", url = "https://example.com"),
            ),
        )
    }
}
