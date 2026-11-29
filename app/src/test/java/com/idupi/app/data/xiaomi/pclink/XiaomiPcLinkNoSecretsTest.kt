package com.idupi.app.data.xiaomi.pclink

import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The PC link carries the login URL (with its long-poll token), the owner's
 * username and password, the 2FA code, the captcha answer, device tokens and
 * BLE beacon keys. This walks the whole revised flow with synthetic secrets and
 * fails if any of them reaches the log sink.
 */
class XiaomiPcLinkNoSecretsTest {

    private val loginUrl =
        "https://account.xiaomi.com/longPolling/loginUrl?lp=SECRET-LONG-POLL&_qrsize=480"
    private val username = "owner@example.com"
    private val password = "PASSWORD-MUST-NOT-LOG"
    private val emailCode = "EMAIL-CODE-123456"
    private val captchaCode = "CAPTCHA-ANSWER-AB12"
    private val deviceToken = "00112233445566778899aabbccddeeff"
    private val beaconKey = "aabbccddeeff00112233445566778899"
    private val mac = "AA:BB:CC:DD:EE:01"

    @Test
    fun `the whole pc link flow never logs credentials codes or keys`() = runTest {
        val lines = mutableListOf<String>()
        val previous = XiaomiLog.sink
        XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            var state = "waiting"
            val transport = XiaomiPcLinkTransport { method, path, _ ->
                when {
                    method == "POST" && path == "/api/v1/xiaomi/link" -> XiaomiPcLinkResponse(
                        200,
                        """{"linkId":"link-1","loginUrl":"$loginUrl"}""",
                    )
                    method == "POST" && path.endsWith("/credentials") -> {
                        state = "needs_code"
                        XiaomiPcLinkResponse(200, """{"ok":true}""")
                    }
                    method == "POST" && path.endsWith("/code") -> {
                        state = "needs_captcha"
                        XiaomiPcLinkResponse(200, """{"ok":true}""")
                    }
                    method == "POST" && path.endsWith("/captcha") -> {
                        state = "scanning"
                        XiaomiPcLinkResponse(200, """{"ok":true}""")
                    }
                    method == "GET" && path == "/api/v1/xiaomi/link/link-1" -> XiaomiPcLinkResponse(
                        200,
                        """{"linkId":"link-1","state":"$state","regionsDone":3,""" +
                            """"regionsTotal":8,"deviceCount":1,"captchaImage":"aGVsbG8="}""",
                    )
                    method == "POST" && path == "/api/v1/xiaomi/link/link-1/claim" -> XiaomiPcLinkResponse(
                        200,
                        """{"devices":[{"did":"123","name":"Purifier","model":"zhimi.airp.mb5",""" +
                            """"mac":"$mac","ip":"192.168.1.20","token":"$deviceToken",""" +
                            """"beaconkey":"$beaconKey","home":"Casa","region":"us"}]}""",
                    )
                    else -> throw AssertionError("unexpected $method $path")
                }
            }
            val client = XiaomiPcLinkClient(transport)

            val link = client.startLink()
            var session = XiaomiPcLinkMachine.started(link, resumed = false)
            client.submitCredentials(link.linkId, username, password)
            session = XiaomiPcLinkMachine.applyStatus(session, client.status(link.linkId))
            client.submitCode(link.linkId, emailCode)
            session = XiaomiPcLinkMachine.applyStatus(session, client.status(link.linkId))
            client.submitCaptcha(link.linkId, captchaCode)
            session = XiaomiPcLinkMachine.applyStatus(session, client.status(link.linkId))
            state = "ready"
            session = XiaomiPcLinkMachine.applyStatus(session, client.status(link.linkId))
            val claim = client.claim(link.linkId)
            XiaomiPcLinkMachine.claimed(session, claim)

            assertTrue("the flow should log progress", lines.any { it.contains("pc_link") })
        } finally {
            XiaomiLog.sink = previous
        }

        val secrets = listOf(
            loginUrl,
            "SECRET-LONG-POLL",
            username,
            password,
            emailCode,
            captchaCode,
            deviceToken,
            beaconKey,
            mac,
        )
        for (secret in secrets) {
            assertFalse(
                "secret leaked into logs: $secret",
                lines.any { it.contains(secret, ignoreCase = true) },
            )
        }
    }
}
