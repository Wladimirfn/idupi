package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.PasswordLoginResult
import com.idupi.app.data.xiaomi.cloud.QrStartResult
import com.idupi.app.data.xiaomi.cloud.XiaomiBinaryResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiLoginClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.security.MessageDigest

/**
 * Login state machine with canned Xiaomi responses: QR success and timeout,
 * password success, captcha + 87001, email ticket, and an unsupported
 * challenge. Responses are strings only; no real account is touched.
 */
class XiaomiLoginClientTest {

    private val ssecurity = "U0VDUkVU"
    private val serviceToken = "SERVICE-TOKEN"

    private fun client(
        transport: FakeXiaomiTransport,
        clock: () -> Long = { 0L },
        sleep: suspend (Long) -> Unit = {},
    ) = XiaomiLoginClient(transport, clockMillis = clock, sleep = sleep)

    @Test
    fun `qr login succeeds and returns the service token`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/longPolling/loginUrl" -> XiaomiHttpResponse(
                    200,
                    """&&&START&&&{"qr":"https://account.xiaomi.com/qr/1.png",""" +
                        """"loginUrl":"https://account.xiaomi.com/lp/1",""" +
                        """"lp":"https://account.xiaomi.com/lp/poll","timeout":5000}""",
                    emptyMap(),
                )
                request.url == "https://account.xiaomi.com/lp/poll" -> XiaomiHttpResponse(
                    200,
                    """&&&START&&&{"code":0,"userId":42,"ssecurity":"$ssecurity",""" +
                        """"location":"https://sts.api.io.mi.com/sts/qr"}""",
                    emptyMap(),
                )
                request.url == "https://sts.api.io.mi.com/sts/qr" -> {
                    transport.cookies["serviceToken"] = serviceToken
                    XiaomiHttpResponse(200, "", emptyMap())
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }
        transport.bytesHandler = { XiaomiBinaryResponse(200, byteArrayOf(1, 2, 3)) }

        val login = client(transport)
        val start = login.startQrLogin()
        assertTrue(start is QrStartResult.Ready)
        val challenge = (start as QrStartResult.Ready).challenge
        assertArrayEquals(byteArrayOf(1, 2, 3), challenge.image)
        assertEquals("https://account.xiaomi.com/lp/1", challenge.loginUrl)

        val result = login.awaitQrLogin(challenge)

        assertTrue(result is com.idupi.app.data.xiaomi.cloud.LoginResult.Success)
        val session = (result as com.idupi.app.data.xiaomi.cloud.LoginResult.Success).session
        assertEquals(ssecurity, session.ssecurity)
        assertEquals(serviceToken, session.serviceToken)
        assertEquals("42", session.userId)
    }

    @Test
    fun `qr login times out after the server timeout`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/longPolling/loginUrl" -> XiaomiHttpResponse(
                    200,
                    """&&&START&&&{"qr":"https://account.xiaomi.com/qr/1.png",""" +
                        """"loginUrl":"https://account.xiaomi.com/lp/1",""" +
                        """"lp":"https://account.xiaomi.com/lp/poll","timeout":100}""",
                    emptyMap(),
                )
                request.url == "https://account.xiaomi.com/lp/poll" -> throw IOException("timeout")
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }
        transport.bytesHandler = { XiaomiBinaryResponse(200, byteArrayOf(1, 2, 3)) }
        var now = 0L
        val clock = { now.also { now += 60L } }

        val login = client(transport, clock = clock)
        val start = login.startQrLogin() as QrStartResult.Ready
        val result = login.awaitQrLogin(start.challenge)

        assertTrue(result is com.idupi.app.data.xiaomi.cloud.LoginResult.Failure)
        assertTrue(
            (result as com.idupi.app.data.xiaomi.cloud.LoginResult.Failure).message.contains("venció"),
        )
    }

    @Test
    fun `password login hashes the password and returns the session`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                request.url == "https://account.xiaomi.com/pass/serviceLoginAuth2" ->
                    XiaomiHttpResponse(
                        200,
                        """&&&START&&&{"ssecurity":"$ssecurity","userId":42,""" +
                            """"location":"https://sts.api.io.mi.com/sts/password"}""",
                        emptyMap(),
                    )
                request.url == "https://sts.api.io.mi.com/sts/password" -> {
                    transport.cookies["serviceToken"] = serviceToken
                    XiaomiHttpResponse(200, "", emptyMap())
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }

        val result = client(transport).loginWithPassword("owner@example.com", "secret-password")

        assertTrue(result is PasswordLoginResult.Success)
        val session = (result as PasswordLoginResult.Success).session
        assertEquals(ssecurity, session.ssecurity)
        assertEquals(serviceToken, session.serviceToken)
        assertEquals("42", session.userId)

        val auth2 = transport.requests.first { it.url.endsWith("serviceLoginAuth2") }
        assertEquals("owner@example.com", auth2.queryValue("user"))
        assertEquals(md5Upper("secret-password"), auth2.queryValue("hash"))
        assertEquals("xiaomiio", auth2.queryValue("sid"))
        assertEquals(false, auth2.followRedirects)
    }

    @Test
    fun `captcha challenge is resubmitted with the code`() = runTest {
        val transport = FakeXiaomiTransport()
        var auth2Calls = 0
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                request.url == "https://account.xiaomi.com/pass/serviceLoginAuth2" -> {
                    auth2Calls += 1
                    if (auth2Calls == 1) {
                        XiaomiHttpResponse(
                            200,
                            """&&&START&&&{"code":70022,"captchaUrl":"https://account.xiaomi.com/captcha/1.png"}""",
                            emptyMap(),
                        )
                    } else {
                        if (request.queryValue("captCode") != "AB12") {
                            throw AssertionError("captcha code not resubmitted")
                        }
                        XiaomiHttpResponse(
                            200,
                            """&&&START&&&{"ssecurity":"$ssecurity","userId":42,""" +
                                """"location":"https://sts.api.io.mi.com/sts/password"}""",
                            emptyMap(),
                        )
                    }
                }
                request.url == "https://sts.api.io.mi.com/sts/password" -> {
                    transport.cookies["serviceToken"] = serviceToken
                    XiaomiHttpResponse(200, "", emptyMap())
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }
        transport.bytesHandler = { XiaomiBinaryResponse(200, byteArrayOf(9, 8, 7)) }

        val login = client(transport)
        val first = login.loginWithPassword("owner@example.com", "secret-password")
        assertTrue(first is PasswordLoginResult.CaptchaRequired)
        assertArrayEquals(byteArrayOf(9, 8, 7), (first as PasswordLoginResult.CaptchaRequired).image)

        val second = login.submitCaptcha("AB12")
        assertTrue(second is PasswordLoginResult.Success)
    }

    @Test
    fun `87001 wrong captcha asks for another code`() = runTest {
        val transport = FakeXiaomiTransport()
        var auth2Calls = 0
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                request.url == "https://account.xiaomi.com/pass/serviceLoginAuth2" -> {
                    auth2Calls += 1
                    when (auth2Calls) {
                        1 -> XiaomiHttpResponse(
                            200,
                            """&&&START&&&{"code":70022,"captchaUrl":"https://account.xiaomi.com/captcha/1.png"}""",
                            emptyMap(),
                        )
                        else -> XiaomiHttpResponse(
                            200,
                            """&&&START&&&{"code":87001,"captchaUrl":"https://account.xiaomi.com/captcha/2.png"}""",
                            emptyMap(),
                        )
                    }
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }
        transport.bytesHandler = { url ->
            if (url.endsWith("1.png")) {
                XiaomiBinaryResponse(200, byteArrayOf(1))
            } else {
                XiaomiBinaryResponse(200, byteArrayOf(2))
            }
        }

        val login = client(transport)
        val first = login.loginWithPassword("owner@example.com", "secret-password")
        assertTrue(first is PasswordLoginResult.CaptchaRequired)

        val second = login.submitCaptcha("WRONG")
        assertTrue(second is PasswordLoginResult.CaptchaRequired)
        val captcha = second as PasswordLoginResult.CaptchaRequired
        assertTrue(captcha.wrongCode)
        assertArrayEquals(byteArrayOf(2), captcha.image)
    }

    @Test
    fun `email ticket challenge completes the verification chain`() = runTest {
        val transport = FakeXiaomiTransport()
        transport.handler = { request ->
            when {
                request.url == "https://account.xiaomi.com/pass/serviceLogin" ->
                    XiaomiHttpResponse(200, """&&&START&&&{"_sign":"SIGN-VALUE"}""", emptyMap())
                request.url == "https://account.xiaomi.com/pass/serviceLoginAuth2" ->
                    XiaomiHttpResponse(
                        200,
                        """&&&START&&&{"code":70016,"notificationUrl":""" +
                            """"https://account.xiaomi.com/identity/list?sid=xiaomiio&context=CTX1"}""",
                        emptyMap(),
                    )
                request.url.substringBefore('?') == "https://account.xiaomi.com/identity/list" ->
                    XiaomiHttpResponse(200, "{}", emptyMap())
                request.url == "https://account.xiaomi.com/identity/auth/sendEmailTicket" ->
                    XiaomiHttpResponse(200, "{}", emptyMap())
                request.url == "https://account.xiaomi.com/identity/auth/verifyEmail" -> {
                    if (request.formValue("ticket") != "654321") {
                        throw AssertionError("email code not submitted")
                    }
                    XiaomiHttpResponse(
                        200,
                        """{"location":"https://account.xiaomi.com/identity/result/check?ctx=CTX1"}""",
                        emptyMap(),
                    )
                }
                request.url.startsWith("https://account.xiaomi.com/identity/result/check") ->
                    XiaomiHttpResponse(
                        302,
                        "",
                        mapOf("location" to "https://account.xiaomi.com/pass/serviceLoginAuth2/end?ctx=CTX1"),
                    )
                request.url.startsWith("https://account.xiaomi.com/pass/serviceLoginAuth2/end") ->
                    XiaomiHttpResponse(
                        200,
                        "ok",
                        mapOf(
                            "extension-pragma" to """{"ssecurity":"$ssecurity"}""",
                            "location" to "https://sts.api.io.mi.com/sts",
                        ),
                    )
                request.url == "https://sts.api.io.mi.com/sts" -> {
                    transport.cookies["serviceToken"] = serviceToken
                    XiaomiHttpResponse(200, "", emptyMap())
                }
                else -> throw AssertionError("unexpected ${request.method} ${request.url}")
            }
        }

        val login = client(transport)
        val challenge = login.loginWithPassword("owner@example.com", "secret-password")
        assertTrue(challenge is PasswordLoginResult.EmailCodeRequired)
        assertEquals("CTX1", (challenge as PasswordLoginResult.EmailCodeRequired).context)

        val result = login.submitEmailCode("654321")

        assertTrue(result is PasswordLoginResult.Success)
        val session = (result as PasswordLoginResult.Success).session
        assertEquals(ssecurity, session.ssecurity)
        assertEquals(serviceToken, session.serviceToken)
    }

    @Test
    fun `unsupported challenge fails with guidance`() = runTest {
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

        val result = client(transport).loginWithPassword("owner@example.com", "secret-password")

        assertTrue(result is PasswordLoginResult.Failure)
        assertTrue((result as PasswordLoginResult.Failure).message.contains("QR"))
    }

    private fun md5Upper(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray())
            .joinToString("") { "%02X".format(it) }
}
