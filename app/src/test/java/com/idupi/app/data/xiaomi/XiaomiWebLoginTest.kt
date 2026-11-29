package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.LoginResult
import com.idupi.app.data.xiaomi.cloud.PasswordLoginResult
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.data.xiaomi.cloud.XiaomiLoginClient
import com.idupi.app.data.xiaomi.cloud.XiaomiWebChallengeType
import com.idupi.app.data.xiaomi.cloud.XiaomiWebCookies
import com.idupi.app.data.xiaomi.cloud.XiaomiWebNavigation
import com.idupi.app.data.xiaomi.cloud.XiaomiWebNavigationPolicy
import com.idupi.app.data.xiaomi.cloud.XiaomiDiag
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * WebView sign-in (T8): cookie harvesting, the passToken -> serviceLogin ->
 * location -> serviceToken chain with mocked responses, Google interception and
 * the diagnostics that must never print query strings or cookie values.
 */
class XiaomiWebLoginTest {

    private val ssecurity = "U0VDUkVU"
    private val serviceToken = "SERVICE-TOKEN"
    private val passToken = "PASS-TOKEN-MUST-NOT-LOG"

    // --- Cookies ------------------------------------------------------------

    @Test
    fun `cookie header yields passToken userId and deviceId`() {
        val cookies = XiaomiWebCookies.loginCookies(
            "passToken=v2:abc==; userId=42; deviceId=dev-1; other=x",
        )

        assertEquals("v2:abc==", cookies?.passToken)
        assertEquals("42", cookies?.userId)
        assertEquals("dev-1", cookies?.deviceId)
    }

    @Test
    fun `missing or blank login cookies are not a completed login`() {
        assertNull(XiaomiWebCookies.loginCookies("passToken=abc"))
        assertNull(XiaomiWebCookies.loginCookies("userId=42"))
        assertNull(XiaomiWebCookies.loginCookies("passToken=; userId=42"))
        assertNull(XiaomiWebCookies.loginCookies("passToken=abc; userId= "))
        assertNull(XiaomiWebCookies.loginCookies(null))
    }

    @Test
    fun `cookie parsing trims pairs and keeps values with equals`() {
        assertEquals(
            mapOf("a" to "b=c", "userId" to "42"),
            XiaomiWebCookies.parse(" a = b=c ; userId=42 ;; "),
        )
    }

    // --- passToken chain ----------------------------------------------------

    @Test
    fun `pass token login follows the location and returns the session`() = runTest {
        val transport = FakeXiaomiTransport()
        var seeded: Map<String, String> = emptyMap()
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/pass/serviceLogin" -> {
                    seeded = transport.cookies.toMap()
                    assertEquals("xiaomiio", request.queryValue("sid"))
                    assertEquals("true", request.queryValue("_json"))
                    XiaomiHttpResponse(
                        200,
                        """&&&START&&&{"ssecurity":"$ssecurity","userId":42,""" +
                            """"location":"https://sts.api.io.mi.com/sts/web"}""",
                        emptyMap(),
                    )
                }
                request.url == "https://sts.api.io.mi.com/sts/web" -> {
                    transport.cookies["serviceToken"] = serviceToken
                    XiaomiHttpResponse(200, "", emptyMap())
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }

        val result = XiaomiLoginClient(transport).loginWithPassToken(passToken, "42", "DEVICE-1")

        assertTrue(result is LoginResult.Success)
        val session = (result as LoginResult.Success).session
        assertEquals(ssecurity, session.ssecurity)
        assertEquals(serviceToken, session.serviceToken)
        assertEquals("42", session.userId)
        assertEquals(passToken, seeded["passToken"])
        assertEquals("42", seeded["userId"])
        assertEquals("DEVICE-1", seeded["deviceId"])
    }

    @Test
    fun `pass token login fails when Xiaomi returns an error code`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            assertEquals("https://account.xiaomi.com/pass/serviceLogin", request.url)
            XiaomiHttpResponse(200, """&&&START&&&{"code":70016,"desc":"blocked"}""", emptyMap())
        }

        val result = XiaomiLoginClient(transport).loginWithPassToken(passToken, "42")

        assertTrue(result is LoginResult.Failure)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun `pass token login fails without ssecurity and does not follow the location`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            assertEquals("https://account.xiaomi.com/pass/serviceLogin", request.url)
            XiaomiHttpResponse(
                200,
                """&&&START&&&{"userId":42,"location":"https://sts.api.io.mi.com/sts/web"}""",
                emptyMap(),
            )
        }

        val result = XiaomiLoginClient(transport).loginWithPassToken(passToken, "42")

        assertTrue(result is LoginResult.Failure)
        assertEquals(1, transport.requests.size)
    }

    // --- Google interception ------------------------------------------------

    @Test
    fun `google sign in navigation is blocked inside the webview`() {
        assertEquals(
            XiaomiWebNavigation.BLOCKED_GOOGLE,
            XiaomiWebNavigationPolicy.decide(
                "https://accounts.google.com/o/oauth2/v2/auth?client_id=x",
                desktopUserAgent = false,
            ),
        )
        assertEquals(
            XiaomiWebNavigation.BLOCKED_GOOGLE,
            XiaomiWebNavigationPolicy.decide(
                "https://consent.google.com/m?continue=x",
                desktopUserAgent = false,
            ),
        )
        assertEquals(
            XiaomiWebNavigation.BLOCKED_GOOGLE,
            XiaomiWebNavigationPolicy.decide(
                "https://www.google.com/accounts/Logout",
                desktopUserAgent = false,
            ),
        )
    }

    @Test
    fun `xiaomi pages load and the desktop user agent is the labeled retry`() {
        assertEquals(
            XiaomiWebNavigation.LOAD,
            XiaomiWebNavigationPolicy.decide(
                "https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_locale=es_ES",
                desktopUserAgent = false,
            ),
        )
        assertEquals(
            XiaomiWebNavigation.LOAD,
            XiaomiWebNavigationPolicy.decide(
                "https://accounts.google.com/o/oauth2/v2/auth?client_id=x",
                desktopUserAgent = true,
            ),
        )
        assertEquals(
            XiaomiWebNavigation.EXTERNAL,
            XiaomiWebNavigationPolicy.decide("not a url", desktopUserAgent = false),
        )
    }

    @Test
    fun `only xiaomi https pages stay inside the webview`() {
        listOf(
            "https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&_locale=es_ES",
            "https://id.account.xiaomi.com/pass/verify",
            "https://login.mi.com/pass/serviceLogin",
        ).forEach { url ->
            assertEquals(
                "expected LOAD for $url",
                XiaomiWebNavigation.LOAD,
                XiaomiWebNavigationPolicy.decide(url, desktopUserAgent = false),
            )
        }

        listOf(
            // Another origin, even over https.
            "https://evil.example/pass/serviceLogin",
            // A login-looking subdomain of the attacker.
            "https://account.xiaomi.com.evil.example/pass/serviceLogin",
            // userinfo cannot smuggle the allowlisted host.
            "https://account.xiaomi.com@evil.example/pass/serviceLogin",
            // Plain http, local files and data URLs never load in the WebView.
            "http://account.xiaomi.com/pass/serviceLogin",
            "file:///sdcard/secret.html",
            "data:text/html,<script>alert(1)</script>",
        ).forEach { url ->
            assertEquals(
                "expected EXTERNAL for $url",
                XiaomiWebNavigation.EXTERNAL,
                XiaomiWebNavigationPolicy.decide(url, desktopUserAgent = false),
            )
        }
    }

    @Test
    fun `a notification url on another origin is sent to the browser`() {
        assertEquals(
            XiaomiWebNavigation.EXTERNAL,
            XiaomiWebNavigationPolicy.decide(
                "https://evil.example/identity/list?context=CTX1",
                desktopUserAgent = false,
            ),
        )
        assertEquals(
            XiaomiWebNavigation.LOAD,
            XiaomiWebNavigationPolicy.decide(
                "https://account.xiaomi.com/identity/list?context=CTX1",
                desktopUserAgent = false,
            ),
        )
    }

    // --- Challenge routing --------------------------------------------------

    @Test
    fun `notification challenge opens the webview instead of failing`() = runTest {
        val transport = FakeXiaomiTransport()
        val notificationUrl =
            "https://account.xiaomi.com/identity/list?sid=xiaomiio&context=CTX1"
        transport.handler = { request ->
            when (request.url) {
                "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                "https://account.xiaomi.com/pass/serviceLoginAuth2" ->
                    XiaomiHttpResponse(
                        200,
                        """&&&START&&&{"code":70016,"notificationUrl":"$notificationUrl"}""",
                        emptyMap(),
                    )
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }

        transport.cookies["ick"] = "ICK-COOKIE"

        val result = XiaomiLoginClient(transport)
            .loginWithPassword("owner@example.com", "secret-password")

        assertTrue(result is PasswordLoginResult.WebChallengeRequired)
        val challenge = result as PasswordLoginResult.WebChallengeRequired
        assertEquals(notificationUrl, challenge.url)
        assertEquals(XiaomiWebChallengeType.NOTIFICATION, challenge.type)
        assertEquals("ICK-COOKIE", challenge.ickCookie)
    }

    @Test
    fun `unsupported challenge opens the xiaomi login page in the webview`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            when (request.url) {
                "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                "https://account.xiaomi.com/pass/serviceLoginAuth2" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"code":70016,"desc":"blocked"}""", emptyMap())
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }

        val result = XiaomiLoginClient(transport)
            .loginWithPassword("owner@example.com", "secret-password")

        assertTrue(result is PasswordLoginResult.WebChallengeRequired)
        val challenge = result as PasswordLoginResult.WebChallengeRequired
        assertEquals(XiaomiWebNavigationPolicy.LOGIN_URL, challenge.url)
        assertEquals(XiaomiWebChallengeType.UNSUPPORTED, challenge.type)
    }

    // --- Diagnostics --------------------------------------------------------

    @Test
    fun `diagnostics print hosts paths and presence but never query or cookie values`() {
        val lines = mutableListOf<String>()
        val previous = XiaomiLog.sink
        XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            XiaomiDiag.webviewPage(
                "https://account.xiaomi.com/pass/serviceLogin" +
                    "?sid=xiaomiio&passToken=$passToken&email=owner%40example.com",
            )
            XiaomiDiag.cookiePresent("passToken", true)
            XiaomiDiag.cookiePresent("userId", false)
            XiaomiDiag.serviceLogin(200, 0)
            XiaomiDiag.locationFollowed(true)
            XiaomiDiag.region("us", 3)
            XiaomiDiag.qrPoll("waiting")
            XiaomiDiag.challenge(XiaomiWebChallengeType.NOTIFICATION)
        } finally {
            XiaomiLog.sink = previous
        }

        val joined = lines.joinToString("\n")
        assertTrue(lines.isNotEmpty())
        assertTrue(lines.all { it.startsWith("IdupiXiaomi ") })
        assertTrue(joined.contains("account.xiaomi.com/pass/serviceLogin"))
        assertTrue(joined.contains("cookie_present passToken=yes"))
        assertTrue(joined.contains("cookie_present userId=no"))
        assertTrue(joined.contains("service_login status=200 code=0"))
        assertTrue(joined.contains("location_followed yes"))
        assertTrue(joined.contains("region=us devices=3"))
        assertTrue(joined.contains("qr_poll=waiting"))
        assertTrue(joined.contains("challenge=notification"))
        assertFalse(joined.contains(passToken))
        assertFalse(joined.contains("sid="))
        assertFalse(joined.contains("owner"))
        assertFalse(joined.contains("?"))
    }

    @Test
    fun `url sanitizer keeps only host and path`() {
        assertEquals(
            "account.xiaomi.com/pass/serviceLogin",
            XiaomiDiag.sanitizeUrl(
                "https://account.xiaomi.com/pass/serviceLogin?sid=xiaomiio&token=SECRET#frag",
            ),
        )
        assertEquals(
            "account.xiaomi.com",
            XiaomiDiag.sanitizeUrl("https://account.xiaomi.com?token=SECRET"),
        )
        assertFalse(XiaomiDiag.sanitizeUrl("not a url").contains("token"))
    }
}
