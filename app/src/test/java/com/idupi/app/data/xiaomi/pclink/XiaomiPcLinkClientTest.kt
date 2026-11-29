package com.idupi.app.data.xiaomi.pclink

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Client for the PC-assisted link contract (T9): the five endpoints, their
 * DTOs and the typed failures. The fake transport is the server, so this pins
 * the exact paths and bodies the server worker implements in parallel.
 */
class XiaomiPcLinkClientTest {

    private class FakeTransport(
        private val responder: (String, String, String?) -> XiaomiPcLinkResponse,
    ) : XiaomiPcLinkTransport {
        val calls = mutableListOf<String>()

        val bodies = mutableListOf<String?>()

        override suspend fun call(method: String, path: String, body: String?): XiaomiPcLinkResponse {
            calls += "$method $path"
            bodies += body
            return responder(method, path, body)
        }
    }

    @Test
    fun `start posts the contract path and parses the link`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/v1/xiaomi/link", path)
            XiaomiPcLinkResponse(
                200,
                """{"linkId":"link-1",""" +
                    """"loginUrl":"https://account.xiaomi.com/longPolling/loginUrl?lp=secret",""" +
                    """"expiresAt":"2026-11-28T22:00:00.000Z"}""",
            )
        }

        val link = XiaomiPcLinkClient(transport).startLink()

        assertEquals("link-1", link.linkId)
        assertEquals("https://account.xiaomi.com/longPolling/loginUrl?lp=secret", link.loginUrl)
        assertEquals("2026-11-28T22:00:00.000Z", link.expiresAt)
        assertEquals(listOf("POST /api/v1/xiaomi/link"), transport.calls)
        // The revision makes the password route the primary one.
        assertEquals("""{"method":"password"}""", transport.bodies.single())
    }

    @Test
    fun `start can ask the server for the qr engine`() = runTest {
        val transport = FakeTransport { _, _, body ->
            assertEquals("""{"method":"qr"}""", body)
            XiaomiPcLinkResponse(200, """{"linkId":"link-2","loginUrl":"https://account.xiaomi.com/x"}""")
        }

        val link = XiaomiPcLinkClient(transport).startLink(XiaomiPcLinkMethod.QR)

        assertEquals("link-2", link.linkId)
    }

    @Test
    fun `credentials are posted once to the link`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/v1/xiaomi/link/link-1/credentials", path)
            val payload = Json.parseToJsonElement(body!!).jsonObject
            assertEquals("owner@example.com", payload["username"]!!.jsonPrimitive.content)
            assertEquals("PASSWORD-SECRET", payload["password"]!!.jsonPrimitive.content)
            XiaomiPcLinkResponse(200, """{"ok":true}""")
        }

        XiaomiPcLinkClient(transport).submitCredentials("link-1", "owner@example.com", "PASSWORD-SECRET")

        assertEquals(listOf("POST /api/v1/xiaomi/link/link-1/credentials"), transport.calls)
    }

    @Test
    fun `the email code is posted to the link`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/v1/xiaomi/link/link-1/code", path)
            assertEquals("123456", Json.parseToJsonElement(body!!).jsonObject["code"]!!.jsonPrimitive.content)
            XiaomiPcLinkResponse(200, """{"ok":true}""")
        }

        XiaomiPcLinkClient(transport).submitCode("link-1", "123456")

        assertEquals(listOf("POST /api/v1/xiaomi/link/link-1/code"), transport.calls)
    }

    @Test
    fun `the captcha answer is posted to the link`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/v1/xiaomi/link/link-1/captcha", path)
            assertEquals("AB12", Json.parseToJsonElement(body!!).jsonObject["code"]!!.jsonPrimitive.content)
            XiaomiPcLinkResponse(200, """{"ok":true}""")
        }

        XiaomiPcLinkClient(transport).submitCaptcha("link-1", "AB12")

        assertEquals(listOf("POST /api/v1/xiaomi/link/link-1/captcha"), transport.calls)
    }

    @Test
    fun `submitting to a gone link raises Gone`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(410, """{"code":"GONE"}""") }

        try {
            XiaomiPcLinkClient(transport).submitCredentials("link-1", "owner", "secret")
            throw AssertionError("expected Gone")
        } catch (e: XiaomiPcLinkException.Gone) {
            assertEquals("Ese enlace ya se usó o venció.", e.message)
        }
    }

    @Test
    fun `active link is null on the contract 404`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(404, """{"code":"NOT_FOUND"}""") }

        assertNull(XiaomiPcLinkClient(transport).activeLink())

        assertEquals(listOf("GET /api/v1/xiaomi/link/active"), transport.calls)
    }

    @Test
    fun `active link parses when the agent started one`() = runTest {
        val transport = FakeTransport { _, _, _ ->
            XiaomiPcLinkResponse(200, """{"linkId":"agent-1","loginUrl":"https://account.xiaomi.com/x"}""")
        }

        val link = XiaomiPcLinkClient(transport).activeLink()

        assertEquals("agent-1", link?.linkId)
        assertEquals("https://account.xiaomi.com/x", link?.loginUrl)
    }

    @Test
    fun `status parses the progress contract`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("GET", method)
            assertEquals("/api/v1/xiaomi/link/link-1", path)
            XiaomiPcLinkResponse(
                200,
                """{"linkId":"link-1","state":"scanning","regionsDone":3,""" +
                    """"regionsTotal":8,"deviceCount":4}""",
            )
        }

        val status = XiaomiPcLinkClient(transport).status("link-1")

        assertEquals("link-1", status.linkId)
        assertEquals("scanning", status.state)
        assertEquals(3, status.regionsDone)
        assertEquals(8, status.regionsTotal)
        assertEquals(4, status.deviceCount)
        assertNull(status.error)
    }

    @Test
    fun `failed status carries the server error`() = runTest {
        val transport = FakeTransport { _, _, _ ->
            XiaomiPcLinkResponse(
                200,
                """{"linkId":"link-1","state":"failed","regionsDone":0,""" +
                    """"regionsTotal":8,"deviceCount":0,"error":"Xiaomi rechazó la sesión."}""",
            )
        }

        val status = XiaomiPcLinkClient(transport).status("link-1")

        assertEquals("failed", status.state)
        assertEquals("Xiaomi rechazó la sesión.", status.error)
    }

    @Test
    fun `needs captcha carries the base64 image`() = runTest {
        val transport = FakeTransport { _, _, _ ->
            XiaomiPcLinkResponse(
                200,
                """{"linkId":"link-1","state":"needs_captcha","regionsDone":0,""" +
                    """"regionsTotal":8,"deviceCount":0,"captchaImage":"aGVsbG8="}""",
            )
        }

        val status = XiaomiPcLinkClient(transport).status("link-1")

        assertEquals("needs_captcha", status.state)
        assertEquals("aGVsbG8=", status.captchaImage)
    }

    @Test
    fun `claim parses devices and maps them to candidates`() = runTest {
        val transport = FakeTransport { method, path, body ->
            assertEquals("POST", method)
            assertEquals("/api/v1/xiaomi/link/link-1/claim", path)
            XiaomiPcLinkResponse(
                200,
                """{"devices":[""" +
                    """{"did":"123","name":"Purifier","model":"zhimi.airp.mb5",""" +
                    """"mac":"AA:BB:CC:DD:EE:01","ip":"192.168.1.20",""" +
                    """"token":"00112233445566778899aabbccddeeff",""" +
                    """"beaconkey":null,"home":"Casa","region":"us"},""" +
                    """{"did":"blt.3.1","name":"Scale","model":"xiaomi.scales.ms113",""" +
                    """"mac":"AA:BB:CC:DD:EE:02","ip":"","token":"",""" +
                    """"beaconkey":"aabbccddeeff00112233445566778899",""" +
                    """"home":"Casa","region":"de"}]}""",
            )
        }

        val claim = XiaomiPcLinkClient(transport).claim("link-1")

        assertEquals(2, claim.devices.size)
        val wifi = claim.devices[0].toCandidate()
        assertEquals("123", wifi.did)
        assertEquals("Purifier", wifi.name)
        assertEquals("zhimi.airp.mb5", wifi.model)
        assertEquals("AA:BB:CC:DD:EE:01", wifi.mac)
        assertEquals("192.168.1.20", wifi.ip)
        assertEquals("00112233445566778899aabbccddeeff", wifi.token)
        assertNull(wifi.beaconKey)
        assertEquals("Casa", wifi.home)
        assertEquals("us", wifi.server)
        assertFalse(wifi.isBluetooth)

        val ble = claim.devices[1].toCandidate()
        assertEquals("blt.3.1", ble.did)
        assertTrue(ble.isBluetooth)
        assertEquals("aabbccddeeff00112233445566778899", ble.beaconKey)
        assertEquals("de", ble.server)
    }

    @Test
    fun `claim ignores devices without a did`() = runTest {
        val transport = FakeTransport { _, _, _ ->
            XiaomiPcLinkResponse(200, """{"devices":[{"did":"","name":"Broken"},{"did":"1"}]}""")
        }

        val claim = XiaomiPcLinkClient(transport).claim("link-1")

        assertEquals(listOf("1"), claim.devices.map { it.did })
    }

    @Test
    fun `a claimed link answers 410 with Gone`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(410, """{"code":"GONE"}""") }

        val error = try {
            XiaomiPcLinkClient(transport).claim("link-1")
            throw AssertionError("expected Gone")
        } catch (e: XiaomiPcLinkException.Gone) {
            e
        }

        assertEquals("Ese enlace ya se usó o venció.", error.message)
    }

    @Test
    fun `a missing link answers 404 with NotFound`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(404, """{"code":"NOT_FOUND"}""") }

        try {
            XiaomiPcLinkClient(transport).status("link-1")
            throw AssertionError("expected NotFound")
        } catch (e: XiaomiPcLinkException.NotFound) {
            assertEquals("La PC no tiene un enlace activo.", e.message)
        }
    }

    @Test
    fun `other server errors are typed with their status`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(500, "boom") }

        try {
            XiaomiPcLinkClient(transport).startLink()
            throw AssertionError("expected Rejected")
        } catch (e: XiaomiPcLinkException.Rejected) {
            assertEquals(500, e.status)
        }
    }

    @Test
    fun `malformed bodies are rejected`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(200, "not json") }

        try {
            XiaomiPcLinkClient(transport).startLink()
            throw AssertionError("expected Malformed")
        } catch (e: XiaomiPcLinkException.Malformed) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `a start without a login url is rejected`() = runTest {
        val transport = FakeTransport { _, _, _ -> XiaomiPcLinkResponse(200, """{"linkId":"link-1"}""") }

        try {
            XiaomiPcLinkClient(transport).startLink()
            throw AssertionError("expected Malformed")
        } catch (e: XiaomiPcLinkException.Malformed) {
            assertTrue(e.message!!.isNotBlank())
        }
    }

    @Test
    fun `cancel sends DELETE and tolerates an already gone link`() = runTest {
        val responses = ArrayDeque(
            listOf(
                XiaomiPcLinkResponse(204, ""),
                XiaomiPcLinkResponse(404, ""),
                XiaomiPcLinkResponse(410, ""),
                XiaomiPcLinkResponse(500, "boom"),
            ),
        )
        val transport = FakeTransport { method, path, body ->
            assertEquals("DELETE", method)
            assertTrue(path.startsWith("/api/v1/xiaomi/link/"))
            responses.removeFirst()
        }
        val client = XiaomiPcLinkClient(transport)

        assertTrue(client.cancel("link-1"))
        assertTrue(client.cancel("link-1"))
        assertTrue(client.cancel("link-1"))
        assertFalse(client.cancel("link-1"))
        assertEquals(
            List(4) { "DELETE /api/v1/xiaomi/link/link-1" },
            transport.calls,
        )
    }

    @Test
    fun `the server state is reduced to a known phase before logging`() = runTest {
        val lines = mutableListOf<String>()
        val previous = com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink
        com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        val secret = "SECRET-STATE-1234"
        try {
            val transport = FakeTransport { _, _, _ ->
                XiaomiPcLinkResponse(
                    200,
                    """{"linkId":"link-1","state":"scanning\n$secret","regionsDone":0,""" +
                        """"regionsTotal":8,"deviceCount":0}""",
                )
            }
            XiaomiPcLinkClient(transport).status("link-1")
        } finally {
            com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = previous
        }

        assertTrue(lines.any { it.contains("pc_link status") })
        assertTrue(lines.any { it.contains("state=unknown") })
        assertFalse(lines.any { it.contains(secret) })
        assertFalse(lines.any { it.contains("\n") })
    }

    @Test
    fun `a known server state logs its enum name only`() = runTest {
        val lines = mutableListOf<String>()
        val previous = com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink
        com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            val transport = FakeTransport { _, _, _ ->
                XiaomiPcLinkResponse(
                    200,
                    """{"linkId":"link-1","state":"NEEDS_CAPTCHA","regionsDone":0,""" +
                        """"regionsTotal":8,"deviceCount":0}""",
                )
            }
            XiaomiPcLinkClient(transport).status("link-1")
        } finally {
            com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = previous
        }

        assertTrue(lines.any { it.contains("state=needs_captcha") })
    }

    @Test
    fun `errors map to user messages without any url`() {
        assertEquals(
            "Ese enlace ya se usó o venció. Empieza de nuevo.",
            XiaomiPcLinkErrors.message(XiaomiPcLinkException.Gone()),
        )
        assertEquals(
            "La PC no tiene ese enlace activo. Empieza de nuevo.",
            XiaomiPcLinkErrors.message(XiaomiPcLinkException.NotFound()),
        )
        assertEquals(
            "La PC rechazó la sesión. Revisa el token en Conexión.",
            XiaomiPcLinkErrors.message(XiaomiPcLinkException.Rejected(401)),
        )
        assertEquals(
            "No pude hablar con la PC. Revisa la conexión.",
            XiaomiPcLinkErrors.message(java.io.IOException("socket closed")),
        )
    }

    @Test
    fun `a missing password route is told apart from a real failure`() {
        assertTrue(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(XiaomiPcLinkException.NotFound()),
        )
        assertTrue(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(XiaomiPcLinkException.Rejected(405)),
        )
        assertTrue(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(XiaomiPcLinkException.Rejected(404)),
        )
        assertFalse(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(XiaomiPcLinkException.Rejected(500)),
        )
        assertFalse(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(XiaomiPcLinkException.Gone()),
        )
        assertFalse(
            XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(java.io.IOException("socket closed")),
        )
    }
}
