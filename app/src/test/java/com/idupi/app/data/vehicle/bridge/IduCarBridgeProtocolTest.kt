package com.idupi.app.data.vehicle.bridge

import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarBridgeProtocolTest {

    @Test
    fun `generates valid 6-digit pins, 256-bit tokens, and compares in constant time`() {
        repeat(20) {
            val pin = IduCarBridgeProtocol.generatePin()
            assertTrue("expected 6-digit pin, got $pin", IduCarBridgeProtocol.isValidPinFormat(pin))
        }
        val token = IduCarBridgeProtocol.generateSessionToken()
        assertTrue(IduCarBridgeProtocol.isValidSessionToken(token))
        assertFalse(IduCarBridgeProtocol.isValidSessionToken("short"))
        assertTrue(IduCarBridgeProtocol.constantTimeEquals("482910", "482910"))
        assertFalse(IduCarBridgeProtocol.constantTimeEquals("482910", "482911"))
        assertFalse(IduCarBridgeProtocol.constantTimeEquals("", ""))
    }

    @Test
    fun `derives identical ECDH P-256 session token on both sides without transmitting token or PIN`() {
        val pin = "482910"
        val nonce = IduCarBridgeProtocol.generateNonce()
        val serverKp = IduCarBridgeProtocol.generateEphemeralEcKeyPair()
        val clientKp = IduCarBridgeProtocol.generateEphemeralEcKeyPair()
        val serverPub = IduCarBridgeProtocol.encodePublicKeyBase64(serverKp)
        val clientPub = IduCarBridgeProtocol.encodePublicKeyBase64(clientKp)

        // Both public keys are bound into the PIN proof (blocks MITM key swapping)
        val proof = IduCarBridgeProtocol.computePairProof(pin, nonce, serverPub, clientPub)
        assertEquals(64, proof.length)
        assertTrue(
            IduCarBridgeProtocol.constantTimeEquals(
                proof,
                IduCarBridgeProtocol.computePairProof(pin, nonce, serverPub, clientPub),
            )
        )
        assertFalse(
            IduCarBridgeProtocol.constantTimeEquals(
                proof,
                IduCarBridgeProtocol.computePairProof("482911", nonce, serverPub, clientPub),
            )
        )
        val mitmKp = IduCarBridgeProtocol.generateEphemeralEcKeyPair()
        val mitmPub = IduCarBridgeProtocol.encodePublicKeyBase64(mitmKp)
        assertFalse(
            IduCarBridgeProtocol.constantTimeEquals(
                proof,
                IduCarBridgeProtocol.computePairProof(pin, nonce, serverPub, mitmPub),
            )
        )

        // Both sides derive the exact same 256-bit session token locally via ECDH
        val serverToken = IduCarBridgeProtocol.deriveEcdhSessionToken(
            ownPrivateKey = serverKp.private,
            peerPublicKeyBase64 = clientPub,
            pin = pin,
            nonce = nonce,
            serverPubKeyB64 = serverPub,
            clientPubKeyB64 = clientPub,
        )
        val clientToken = IduCarBridgeProtocol.deriveEcdhSessionToken(
            ownPrivateKey = clientKp.private,
            peerPublicKeyBase64 = serverPub,
            pin = pin,
            nonce = nonce,
            serverPubKeyB64 = serverPub,
            clientPubKeyB64 = clientPub,
        )
        assertTrue(serverToken != null && IduCarBridgeProtocol.isValidSessionToken(serverToken))
        assertEquals(serverToken, clientToken)

        // Mutual server verification tag matches
        val ack = IduCarBridgeProtocol.computePairAck(serverToken!!, nonce)
        assertTrue(IduCarBridgeProtocol.constantTimeEquals(ack, IduCarBridgeProtocol.computePairAck(clientToken!!, nonce)))

        // Subsequent requests signed with derived token verify cleanly
        val now = 1_765_000_000L
        val body = """{"prompt":"¿Qué hora es?"}"""
        val reqNonce = IduCarBridgeProtocol.generateNonce()
        val sig = IduCarBridgeProtocol.computeRequestSignature(clientToken, "POST", "/iducar/ask", now, reqNonce, body)

        assertTrue(
            IduCarBridgeProtocol.verifyRequestSignature(
                token = serverToken,
                method = "POST",
                path = "/iducar/ask",
                timestampHeader = now.toString(),
                nonceHeader = reqNonce,
                signatureHeader = sig,
                body = body,
                nowSeconds = now + 5,
            )
        )
        assertFalse(
            IduCarBridgeProtocol.verifyRequestSignature(
                token = serverToken,
                method = "POST",
                path = "/iducar/ask",
                timestampHeader = now.toString(),
                nonceHeader = reqNonce,
                signatureHeader = sig,
                body = """{"prompt":"Borra todo"}""",
                nowSeconds = now + 5,
            )
        )
        assertFalse(
            IduCarBridgeProtocol.verifyRequestSignature(
                token = serverToken,
                method = "POST",
                path = "/iducar/ask",
                timestampHeader = now.toString(),
                nonceHeader = reqNonce,
                signatureHeader = sig,
                body = body,
                nowSeconds = now + 120,
            )
        )
        assertNotEquals(
            sig,
            IduCarBridgeProtocol.computeRequestSignature(clientToken, "POST", "/iducar/ask", now, IduCarBridgeProtocol.generateNonce(), body),
        )
    }

    @Test
    fun `enforces strict local IPv4 hosts and same-subnet matching`() {
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("192.168.43.1"))
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("10.0.0.15"))
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("172.16.4.2"))
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("169.254.12.5"))
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("127.0.0.1"))

        // CGNAT 100.64/10 is rejected unless explicitly enabled for Tailscale tun*
        assertFalse(IduCarBridgeProtocol.isAllowedBridgeHost("100.102.144.122", allowTailscaleCgnat = false))
        assertTrue(IduCarBridgeProtocol.isAllowedBridgeHost("100.102.144.122", allowTailscaleCgnat = true))

        assertFalse(IduCarBridgeProtocol.isAllowedBridgeHost("8.8.8.8", allowTailscaleCgnat = true))
        assertFalse(IduCarBridgeProtocol.isAllowedBridgeHost("100.63.255.254", allowTailscaleCgnat = true))
        assertFalse(IduCarBridgeProtocol.isAllowedBridgeHost("100.128.0.1", allowTailscaleCgnat = true))
        assertFalse(IduCarBridgeProtocol.isAllowedBridgeHost("example.com", allowTailscaleCgnat = true))

        // Same subnet checks
        assertTrue(IduCarBridgeProtocol.isSameIpv4Subnet("192.168.43.1", 24, "192.168.43.128"))
        assertFalse(IduCarBridgeProtocol.isSameIpv4Subnet("192.168.43.1", 24, "192.168.44.5"))
        assertFalse(IduCarBridgeProtocol.isSameIpv4Subnet("192.168.43.1", 24, "10.0.0.2"))
        assertTrue(IduCarBridgeProtocol.isSameIpv4Subnet("10.10.0.1", 16, "10.10.255.4"))
        assertFalse(IduCarBridgeProtocol.isSameIpv4Subnet("192.168.43.1", 0, "8.8.8.8"))
    }

    @Test
    fun `parses UTF-8 Spanish JSON POST request with exact byte framing`() {
        val body = """{"prompt":"¿Cómo está el tráfico en Ñuñoa ahora?"}"""
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        assertTrue("Spanish UTF-8 byte length should exceed char length", bodyBytes.size > body.length)

        val raw = buildString {
            append("POST /iducar/ask?v=1 HTTP/1.1\r\n")
            append("Host: 192.168.43.1:8791\r\n")
            append("X-IduCar-Ts: 1765000000\r\n")
            append("Content-Length: ${bodyBytes.size}\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII) + bodyBytes

        val result = IduCarBridgeProtocol.readHttpRequest(ByteArrayInputStream(raw))
        assertTrue(result is BridgeParseResult.Ok)
        val req = (result as BridgeParseResult.Ok).request
        assertEquals("POST", req.method)
        assertEquals("/iducar/ask", req.path)
        assertEquals("1765000000", req.headers["x-iducar-ts"])
        assertEquals(body, req.body)
    }

    @Test
    fun `rejects oversized bodies, malformed lengths, and truncated payloads`() {
        val tooBig = "POST /iducar/ask HTTP/1.1\r\nContent-Length: ${IduCarBridgeProtocol.MAX_BODY_BYTES + 1}\r\n\r\n"
        val bigRes = IduCarBridgeProtocol.readHttpRequest(ByteArrayInputStream(tooBig.toByteArray()))
        assertTrue(bigRes is BridgeParseResult.Error)
        assertEquals(413, (bigRes as BridgeParseResult.Error).statusCode)

        val badLen = "POST /iducar/ask HTTP/1.1\r\nContent-Length: -5\r\n\r\n"
        val badRes = IduCarBridgeProtocol.readHttpRequest(ByteArrayInputStream(badLen.toByteArray()))
        assertTrue(badRes is BridgeParseResult.Error)
        assertEquals(400, (badRes as BridgeParseResult.Error).statusCode)

        val truncated = "POST /iducar/ask HTTP/1.1\r\nContent-Length: 50\r\n\r\n{\"prompt\":\"hi\"}"
        val truncRes = IduCarBridgeProtocol.readHttpRequest(ByteArrayInputStream(truncated.toByteArray()))
        assertTrue(truncRes is BridgeParseResult.Error)
        assertEquals(400, (truncRes as BridgeParseResult.Error).statusCode)
    }

    @Test
    fun `formats HTTP response with exact UTF-8 byte Content-Length and server time`() {
        val json = """{"ok":true,"message":"Respuesta enviada con éxito"}"""
        val expectedBytes = json.toByteArray(Charsets.UTF_8).size
        val framed = IduCarBridgeProtocol.formatHttpResponse(200, "OK", json, serverTimeSeconds = 1_765_000_123L).decodeToString()
        assertTrue(framed.startsWith("HTTP/1.1 200 OK\r\n"))
        assertTrue(framed.contains("Content-Length: $expectedBytes\r\n"))
        assertTrue(framed.contains("X-IduCar-Server-Time: 1765000123\r\n"))
        assertTrue(framed.endsWith(json))
    }

    @Test
    fun `round-trips CarAlertGroup preserving exact itemIds for safe dismissals`() {
        val items = listOf(
            InboxItem(
                id = "n1",
                app = "whatsapp",
                appLabel = "WhatsApp",
                sender = "Camila",
                conversation = "Camila",
                text = "Llegué al estacionamiento",
                summary = "Camila avisó que llegó",
                importance = InboxImportance.HIGH,
                state = InboxItemState.OPEN,
                updatedAt = "2026-12-02T20:10:00Z",
            ),
            InboxItem(
                id = "n2",
                app = "whatsapp",
                appLabel = "WhatsApp",
                sender = "Camila",
                conversation = "Camila",
                text = "Te espero en la entrada",
                importance = InboxImportance.MEDIUM,
                state = InboxItemState.OPEN,
            ),
        )
        val group = CarAlertGroup(
            conversationKey = "whatsapp::camila",
            appLabel = "WhatsApp",
            senderLabel = "Camila",
            items = items,
            highestImportanceRank = 0,
        )

        val dto = IduCarBridgeProtocol.mapGroupToDto(group, canReply = true)
        assertTrue(dto.canReply)
        assertEquals(2, dto.count)
        assertEquals(listOf("n1", "n2"), dto.itemIds)
        assertEquals(InboxImportance.HIGH, dto.importance)

        val restored = IduCarBridgeProtocol.mapDtoToGroup(dto)
        assertEquals("whatsapp::camila", restored.conversationKey)
        assertEquals("Camila", restored.senderLabel)
        assertEquals(listOf("n1", "n2"), restored.items.map { it.id })
        assertEquals(2, restored.count)
        assertEquals(0, restored.highestImportanceRank)
    }

    @Test
    fun `classifies automotive system apps and navigation-media apps cleanly`() {
        val radio = CarQuickApp("com.suzuki.radio", "Radio FM", isSystemApp = true)
        val zlink = CarQuickApp("com.zjinnova.zlink", "ZLink5", isSystemApp = false)
        val youtube = CarQuickApp("com.google.android.youtube", "YouTube", isSystemApp = false)
        val waze = CarQuickApp("com.waze", "Waze", isSystemApp = false)
        val bank = CarQuickApp("cl.banco.app", "Banco", isSystemApp = false)

        assertTrue(VehicleMaintenancePolicy.isCarOrSystemApp(radio))
        assertTrue(VehicleMaintenancePolicy.isCarOrSystemApp(zlink))
        assertFalse(VehicleMaintenancePolicy.isCarOrSystemApp(bank))

        assertTrue(VehicleMaintenancePolicy.isNavOrMediaApp(youtube))
        assertTrue(VehicleMaintenancePolicy.isNavOrMediaApp(waze))
        assertFalse(VehicleMaintenancePolicy.isNavOrMediaApp(bank))
    }
}
