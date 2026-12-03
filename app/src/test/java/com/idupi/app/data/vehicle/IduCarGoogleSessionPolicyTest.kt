package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarGoogleSessionPolicyTest {

    @Test
    fun `required auth cookie names are detected`() {
        assertTrue(IduCarGoogleSessionPolicy.hasAuthCookies("SAPISID=abc; HSID=def"))
        assertTrue(IduCarGoogleSessionPolicy.hasAuthCookies("SID=abc"))
        assertTrue(IduCarGoogleSessionPolicy.hasAuthCookies("__Secure-3PSID=abc; PREF=hl=es"))
    }

    @Test
    fun `non-auth or partial cookie names are not accepted`() {
        assertFalse(IduCarGoogleSessionPolicy.hasAuthCookies("PREF=hl=es; NID=123"))
        assertFalse(IduCarGoogleSessionPolicy.hasAuthCookies("SAPISIDHASH=abc"))
        assertFalse(IduCarGoogleSessionPolicy.hasAuthCookies("MY_SID=abc"))
        assertFalse(IduCarGoogleSessionPolicy.hasAuthCookies(""))
        assertFalse(IduCarGoogleSessionPolicy.hasAuthCookies(null))
    }

    @Test
    fun `cookie names are parsed from a raw cookie string`() {
        assertEquals(
            setOf("SAPISID", "HSID", "PREF"),
            IduCarGoogleSessionPolicy.cookieNames("SAPISID=abc=def; HSID=ghi; PREF=hl=es"),
        )
    }

    @Test
    fun `blocked urls are detected`() {
        assertTrue(
            IduCarGoogleSessionPolicy.isBlockedUrl(
                "https://accounts.google.com/signin/rejected?rrk=1",
            ),
        )
        assertTrue(
            IduCarGoogleSessionPolicy.isBlockedUrl(
                "https://accounts.google.com/v3/signin/disallowed_useragent",
            ),
        )
        assertFalse(
            IduCarGoogleSessionPolicy.isBlockedUrl(
                "https://accounts.google.com/ServiceLogin?service=youtube",
            ),
        )
    }

    @Test
    fun `blocked page text is detected in both languages`() {
        assertTrue(
            IduCarGoogleSessionPolicy.isBlockedPageText(
                "This browser or app may not be secure. Try using a different browser.",
            ),
        )
        assertTrue(
            IduCarGoogleSessionPolicy.isBlockedPageText(
                "Este navegador o esta app podrían no ser seguros.",
            ),
        )
        assertFalse(IduCarGoogleSessionPolicy.isBlockedPageText("Bienvenido a YouTube"))
    }

    @Test
    fun `youtube success urls are accepted`() {
        assertTrue(IduCarGoogleSessionPolicy.isYouTubeUrl("https://m.youtube.com/"))
        assertTrue(IduCarGoogleSessionPolicy.isYouTubeUrl("https://www.youtube.com/watch?v=1"))
        assertTrue(IduCarGoogleSessionPolicy.isYouTubeUrl("https://youtube.com/"))
        assertFalse(IduCarGoogleSessionPolicy.isYouTubeUrl("https://google.com/"))
        assertFalse(IduCarGoogleSessionPolicy.isYouTubeUrl("https://notyoutube.com/"))
        assertFalse(IduCarGoogleSessionPolicy.isYouTubeUrl("not a url"))
    }

    @Test
    fun `the clear list is limited to google and youtube domains`() {
        assertEquals(
            listOf(".google.com", ".youtube.com", "accounts.google.com", "m.youtube.com"),
            IduCarGoogleSessionPolicy.COOKIE_DOMAINS,
        )
        assertTrue("SAPISID" in IduCarGoogleSessionPolicy.AUTH_COOKIE_NAMES)
        assertTrue("SID" in IduCarGoogleSessionPolicy.AUTH_COOKIE_NAMES)
        assertTrue("__Secure-3PSID" in IduCarGoogleSessionPolicy.AUTH_COOKIE_NAMES)
    }

    @Test
    fun `expired headers target the requested domain`() {
        val header = IduCarGoogleSessionPolicy.expiredCookieHeader("SID", ".google.com")
        assertTrue(header.startsWith("SID=;"))
        assertTrue(header.contains("Max-Age=0"))
        assertTrue(header.contains("Domain=.google.com"))
    }
}
