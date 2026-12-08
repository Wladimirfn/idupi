package com.idupi.app.data.vehicle

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarWebPolicyTest {

    @Test
    fun `allows public HTTPS URLs and blocks HTTP, file, javascript, MagicDNS, and local targets`() {
        assertTrue(IduCarWebPolicy.isSafeNavigationUrl("https://m.youtube.com/watch?v=dQw4w9WgXcQ"))
        assertTrue(IduCarWebPolicy.isSafeNavigationUrl("https://www.google.com/search?q=suzuki"))
        assertTrue(IduCarWebPolicy.isSafeNavigationUrl("https://maps.google.com"))

        // Non-HTTPS schemes blocked
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("http://m.youtube.com"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("file:///etc/hosts"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("javascript:alert(1)"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("content://com.idupi.app/secret"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("intent://scan/#Intent;end"))

        // Localhost, trailing dot, single-label MagicDNS, .home.arpa, LAN, CGNAT, and IPv6 literals blocked
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://localhost:8791/iducar/alerts"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://localhost./"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://mypc:8788/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://router.home.arpa/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://127.0.0.1:8788/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://127.0.0.2/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://192.168.1.8:8788/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://10.0.0.1/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://172.16.0.5/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://100.73.94.118:8788/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://desktop.tail123.ts.net/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://shelly.local/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://[::1]/"))
        assertFalse(IduCarWebPolicy.isSafeNavigationUrl("https://2130706433/"))
    }

    @Test
    fun `blocks cleartext HTTP and local subresources while allowing public HTTPS CDN`() {
        assertFalse(IduCarWebPolicy.isBlockedLocalTarget("https://i.ytimg.com/vi/abc/hqdefault.jpg"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("http://example.com/pixel.gif"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("http://192.168.1.50/rpc/Switch.Toggle"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("https://mypc:8788/api/status"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("https://localhost.:8791/iducar/challenge"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("https://nas.home.arpa/"))
        assertTrue(IduCarWebPolicy.isBlockedLocalTarget("file:///data/data/com.idupi.app/files"))
    }

    @Test
    fun `detects private DNS-resolved IP addresses to defeat nip-io and DNS rebinding`() {
        assertTrue(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("192.168.1.8")))
        assertTrue(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("100.73.94.118")))
        assertTrue(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("::1")))
        assertFalse(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("8.8.8.8")))
        assertFalse(IduCarWebPolicy.isPrivateResolvedAddress(InetAddress.getByName("142.250.79.14")))
    }

    @Test
    fun `normalizes bare domains and search queries safely to HTTPS`() {
        assertEquals("https://youtube.com", IduCarWebPolicy.normalizeUserInputToHttps("youtube.com"))
        assertEquals("https://www.google.com", IduCarWebPolicy.normalizeUserInputToHttps("http://www.google.com"))
        assertEquals("https://www.google.com/search?q=clima+santiago", IduCarWebPolicy.normalizeUserInputToHttps("clima santiago"))
        assertNull(IduCarWebPolicy.normalizeUserInputToHttps("   "))
        assertNull(IduCarWebPolicy.normalizeUserInputToHttps("http://192.168.1.1"))
    }

    @Test
    fun `extracts clean automotive toolbar display host`() {
        assertEquals("youtube.com", IduCarWebPolicy.displayHost("https://m.youtube.com/watch?v=123"))
        assertEquals("google.com", IduCarWebPolicy.displayHost("https://www.google.com"))
    }
}
