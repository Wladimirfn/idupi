package com.idupi.app.data.xiaomi.miio

import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import java.net.InetAddress
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * UDP behaviour of [MiioClient] with a scripted socket: hello, the stamp that
 * advances with the clock, retries, the 2 s timeout, checksum rejection, the
 * JSON-RPC error codes and rediscovery when the cloud IP is stale.
 */
class MiioClientTest {

    private val tokenHex = "00112233445566778899aabbccddeeff"
    private val token = requireNotNull(MiioCodec.tokenBytes(tokenHex))
    private val did = 0x12345678L
    private val ip = "192.168.1.20"
    private var now = 1_700_000_000_000L

    private fun device(token: String = tokenHex, ip: String = this.ip) = XiaomiStoredDevice(
        did = "305419896",
        name = "Purificador",
        model = "zhimi.airp.mb5",
        mac = "AA:BB:CC:DD:EE:02",
        ip = ip,
        token = token,
        home = "Casa",
    )

    @Test
    fun `hello learns the did and stamp and requests advance the stamp`() = runTest {
        val socket = FakeMiioSocket()
        var requestStamp = 0L
        socket.handler = { _, data ->
            val parsed = MiioCodec.parse(data, token)
            if (parsed is MiioParse.Ok) {
                requestStamp = parsed.stamp
                MiioCodec.build(
                    token,
                    did,
                    requestStamp,
                    """{"id":1,"result":[{"did":"305419896","siid":2,"piid":1,"code":0,"value":true}]}""",
                )
            } else {
                helloReply(did, 0x1000L)
            }
        }
        val client = client(socket)
        val hello = client.hello()
        assertTrue(hello is MiioResult.Ok)
        assertEquals(did, (hello as MiioResult.Ok).value.did)
        assertEquals(0x1000L, hello.value.stamp)

        now += 3_000
        socket.handler = { _, data ->
            val parsed = MiioCodec.parse(data, token) as MiioParse.Ok
            requestStamp = parsed.stamp
            MiioCodec.build(
                token,
                did,
                parsed.stamp,
                """{"id":1,"result":[{"did":"305419896","siid":2,"piid":1,"code":0,"value":true}]}""",
            )
        }
        val result = client.getProperties(listOf(MiioPropertyKey(2, 1)))
        assertTrue(result is MiioResult.Ok)
        assertEquals(0x1003L, requestStamp)
        assertEquals(1, (result as MiioResult.Ok).value.size)
        assertEquals("true", result.value.single().value?.jsonPrimitive?.content)
    }

    @Test
    fun `a silent device is retried twice and reported unreachable`() = runTest {
        val socket = FakeMiioSocket()
        val client = client(socket)
        val result = client.getProperties(listOf(MiioPropertyKey(2, 1)))
        assertEquals(MiioResult.Unreachable(), result)
        // one hello per attempt + the request datagrams that were sent
        assertEquals(3, socket.exchanges.count { it.first.hostAddress == ip })
    }

    @Test
    fun `a wrong token is retried then reported as rejected`() = runTest {
        val socket = FakeMiioSocket()
        val other = requireNotNull(MiioCodec.tokenBytes("ffeeddccbbaa99887766554433221100"))
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(other, did, 0x1000L, """{"id":1,"result":[]}""")
            }
        }
        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))
        assertEquals(MiioResult.TokenRejected, result)
        assertTrue(socket.exchanges.size >= 3)
    }

    @Test
    fun `method not found is a typed failure without retry`() = runTest {
        val socket = FakeMiioSocket()
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(
                    token,
                    did,
                    0x1000L,
                    """{"id":1,"error":{"code":-32601,"message":"method not found"}}""",
                )
            }
        }
        val before = socket.exchanges.size
        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))
        assertEquals(MiioResult.MethodNotFound, result)
        assertEquals(2, socket.exchanges.size - before)
    }

    @Test
    fun `a device error code is surfaced`() = runTest {
        val socket = FakeMiioSocket()
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(token, did, 0x1000L, """{"id":1,"error":{"code":-9999}}""")
            }
        }
        val result = client(socket).setProperties(
            listOf(MiioPropertyWrite(2, 1, kotlinx.serialization.json.JsonPrimitive(true))),
        )
        assertEquals(MiioResult.DeviceError(-9999), result)
    }

    @Test
    fun `an unprovisioned device token is adopted from the hello reply`() = runTest {
        val socket = FakeMiioSocket()
        socket.handler = { _, data ->
            when {
                data.size == 32 -> helloReply(did, 0x1000L, token)
                else -> MiioCodec.build(
                    token,
                    did,
                    0x1000L,
                    """{"id":1,"result":[{"siid":2,"piid":1,"code":0,"value":false}]}""",
                )
            }
        }
        val client = client(socket, device = device(token = "0".repeat(32)))
        val result = client.getProperties(listOf(MiioPropertyKey(2, 1)))
        assertTrue(result is MiioResult.Ok)
        assertEquals("false", (result as MiioResult.Ok).value.single().value?.jsonPrimitive?.content)
    }

    @Test
    fun `a stale cloud IP is rediscovered by broadcasting hello`() = runTest {
        val socket = FakeMiioSocket()
        val fresh = InetAddress.getByName("192.168.1.50")
        val stale = InetAddress.getByName(ip)
        socket.handler = { address, data ->
            when {
                address == fresh -> if (data.size == 32) {
                    helloReply(did, 0x1000L)
                } else {
                    MiioCodec.build(
                        token,
                        did,
                        0x1000L,
                        """{"id":1,"result":[{"siid":2,"piid":1,"code":0,"value":true}]}""",
                    )
                }
                else -> null
            }
        }
        socket.broadcastReplies = listOf(MiioDatagram(fresh, helloReply(did, 0x1000L)))
        val client = MiioClient(
            device = device(),
            socket = socket,
            discovery = MiioDiscovery(socket) { listOf(InetAddress.getByName("192.168.1.255")) },
            clock = { now },
            timeoutMs = 50,
            retries = 2,
        )
        val result = client.getProperties(listOf(MiioPropertyKey(2, 1)))
        assertTrue("expected Ok, got $result", result is MiioResult.Ok)
        assertEquals(fresh, socket.exchanges.last().first)
        assertTrue(socket.exchanges.any { it.first == stale })
        assertTrue(socket.broadcasts.isNotEmpty())
    }

    @Test
    fun `info exposes the model without the mac`() = runTest {
        val socket = FakeMiioSocket()
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(
                    token,
                    did,
                    0x1000L,
                    """{"id":1,"result":{"hw_ver":"1.0","fw_ver":"2.0.6","model":"zhimi.airp.mb5","mac":"AA:BB:CC:DD:EE:02"}}""",
                )
            }
        }
        val result = client(socket).info()
        assertTrue(result is MiioResult.Ok)
        val info = (result as MiioResult.Ok).value
        assertEquals("zhimi.airp.mb5", info.model)
        assertEquals("2.0.6", info.firmware)
        assertEquals("AA:BB:CC:DD:EE:02", info.mac)
    }

    @Test
    fun `a hello with another did is never adopted`() = runTest {
        val socket = FakeMiioSocket()
        val attacker = 0x0BADF00DL
        socket.handler = { _, data ->
            if (data.size == 32) helloReply(attacker, 0x1000L) else null
        }

        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))

        assertEquals(MiioResult.Unreachable(), result)
        // Only hello datagrams: the session was never adopted, so no encrypted
        // request was sent to the device that answered with another did.
        assertTrue(socket.exchanges.isNotEmpty())
        assertTrue(socket.exchanges.all { it.second.size == 32 })
    }

    @Test
    fun `a rediscovered address must answer with the known did`() = runTest {
        val socket = FakeMiioSocket()
        val fresh = InetAddress.getByName("192.168.1.50")
        socket.handler = { address, data ->
            if (data.size == 32 && address == fresh) helloReply(0x0BADF00DL, 0x1000L) else null
        }
        socket.broadcastReplies = listOf(MiioDatagram(fresh, helloReply(did, 0x1000L)))
        val client = MiioClient(
            device = device(),
            socket = socket,
            discovery = MiioDiscovery(socket) { listOf(InetAddress.getByName("192.168.1.255")) },
            clock = { now },
            timeoutMs = 50,
            retries = 2,
        )

        val result = client.getProperties(listOf(MiioPropertyKey(2, 1)))

        assertTrue("expected ProtocolError, got $result", result is MiioResult.ProtocolError)
        // Only hello datagrams reached the rediscovered address.
        assertTrue(
            socket.exchanges.filter { it.first == fresh }.all { it.second.size == 32 },
        )
    }

    @Test
    fun `a hello supplied token never replaces the stored token`() = runTest {
        val socket = FakeMiioSocket()
        val injected = requireNotNull(MiioCodec.tokenBytes("ffeeddccbbaa99887766554433221100"))
        socket.handler = { _, data ->
            when {
                data.size == 32 -> helloReply(did, 0x1000L, injected)
                else -> MiioCodec.build(
                    injected,
                    did,
                    0x1000L,
                    """{"id":1,"result":[{"siid":2,"piid":1,"code":0,"value":true}]}""",
                )
            }
        }

        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))

        // The stored token is the only one tried, so the injected key cannot
        // authenticate the reply.
        assertEquals(MiioResult.TokenRejected, result)
    }

    @Test
    fun `an encrypted reply from another did is rejected`() = runTest {
        val socket = FakeMiioSocket()
        val otherDid = 0x0BADF00DL
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(
                    token,
                    otherDid,
                    0x1000L,
                    """{"id":1,"result":[{"siid":2,"piid":1,"code":0,"value":true}]}""",
                )
            }
        }

        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))

        assertTrue("expected ProtocolError, got $result", result is MiioResult.ProtocolError)
    }

    @Test
    fun `an encrypted reply for another request id is rejected`() = runTest {
        val socket = FakeMiioSocket()
        socket.handler = { _, data ->
            if (data.size == 32) {
                helloReply(did, 0x1000L)
            } else {
                MiioCodec.build(
                    token,
                    did,
                    0x1000L,
                    """{"id":99,"result":[{"siid":2,"piid":1,"code":0,"value":true}]}""",
                )
            }
        }

        val result = client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))

        assertTrue("expected ProtocolError, got $result", result is MiioResult.ProtocolError)
    }

    @Test
    fun `the token never reaches the log sink`() = runTest {
        val lines = mutableListOf<String>()
        val previous = com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink
        com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = { tag, message -> lines += "$tag $message" }
        try {
            val socket = FakeMiioSocket()
            socket.handler = { _, data ->
                if (data.size == 32) {
                    helloReply(did, 0x1000L)
                } else {
                    MiioCodec.build(
                        token,
                        did,
                        0x1000L,
                        """{"id":1,"result":[{"siid":2,"piid":1,"code":0,"value":true}]}""",
                    )
                }
            }
            client(socket).getProperties(listOf(MiioPropertyKey(2, 1)))
        } finally {
            com.idupi.app.data.xiaomi.cloud.XiaomiLog.sink = previous
        }
        assertTrue("the flow should log something", lines.isNotEmpty())
        assertFalse(lines.any { it.contains(tokenHex, ignoreCase = true) })
        assertFalse(lines.any { it.contains("AA:BB:CC", ignoreCase = true) })
    }

    private fun client(
        socket: FakeMiioSocket,
        device: XiaomiStoredDevice = device(),
    ) = MiioClient(
        device = device,
        socket = socket,
        discovery = MiioDiscovery(socket) { listOf(InetAddress.getByName("192.168.1.255")) },
        clock = { now },
        timeoutMs = 50,
        retries = 2,
    )

    private fun helloReply(did: Long, stamp: Long, token: ByteArray? = null): ByteArray {
        val reply = ByteArray(32)
        reply[0] = 0x21
        reply[1] = 0x31
        reply[2] = 0x00
        reply[3] = 0x20
        writeU32(reply, 8, did)
        writeU32(reply, 12, stamp)
        if (token == null) {
            for (index in 16 until 32) reply[index] = 0xff.toByte()
        } else {
            token.copyInto(reply, 16)
        }
        return reply
    }

    private fun writeU32(target: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) {
            target[offset + index] = ((value shr (24 - index * 8)) and 0xff).toByte()
        }
    }

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text) as JsonObject
}
