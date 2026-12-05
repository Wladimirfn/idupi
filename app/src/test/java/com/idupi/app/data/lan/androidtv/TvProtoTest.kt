package com.idupi.app.data.lan.androidtv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hand-written protobuf framing and the messages the driver actually uses. */
class TvProtoTest {

    @Test
    fun `frame decoder buffers a split frame`() {
        val decoder = TvFrameDecoder()
        val frame = byteArrayOf(5, 1, 2, 3, 4, 5)
        assertTrue(decoder.feed(frame, 0, 2).isEmpty())
        assertTrue(decoder.feed(frame, 2, 2).isEmpty())
        val frames = decoder.feed(frame, 4, 2)
        assertEquals(1, frames.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4, 5), frames[0])
    }

    @Test
    fun `frame decoder returns several frames from one read`() {
        val decoder = TvFrameDecoder()
        val stream = byteArrayOf(2, 10, 20, 3, 30, 40, 50)
        val frames = decoder.feed(stream)
        assertEquals(2, frames.size)
        assertArrayEquals(byteArrayOf(10, 20), frames[0])
        assertArrayEquals(byteArrayOf(30, 40, 50), frames[1])
    }

    @Test
    fun `frame decoder supports multi-byte lengths`() {
        val payload = ByteArray(300) { (it and 0xFF).toByte() }
        val header = byteArrayOf(((300 and 0x7F) or 0x80).toByte(), (300 ushr 7).toByte())
        val decoder = TvFrameDecoder()
        assertTrue(decoder.feed(header + payload.copyOfRange(0, 10)).isEmpty())
        val frames = decoder.feed(payload, 10, payload.size - 10)
        assertEquals(1, frames.size)
        assertArrayEquals(payload, frames[0])
    }

    @Test
    fun `pairing messages round-trip every field`() {
        val request = PairingMessage(
            pairingRequest = PairingRequest("atvremote", "IDUPI"),
        )
        val decodedRequest = TvPairingCodec.decode(TvPairingCodec.encode(request))
        assertEquals(2, decodedRequest.protocolVersion)
        assertEquals(PairingMessage.STATUS_OK, decodedRequest.status)
        assertEquals("atvremote", decodedRequest.pairingRequest?.serviceName)
        assertEquals("IDUPI", decodedRequest.pairingRequest?.clientName)

        val ack = TvPairingCodec.decode(
            TvPairingCodec.encode(PairingMessage(pairingRequestAck = PairingRequestAck("TV")))
        )
        assertEquals("TV", ack.pairingRequestAck?.serverName)

        val options = TvPairingCodec.decode(
            TvPairingCodec.encode(
                PairingMessage(
                    options = PairingOptions(
                        inputEncodings = listOf(
                            PairingEncodingSpec(PairingEncodingType.HEXADECIMAL, 6),
                        ),
                        outputEncodings = listOf(
                            PairingEncodingSpec(PairingEncodingType.NUMERIC, 6),
                        ),
                        preferredRole = PairingRole.INPUT,
                    )
                )
            )
        )
        assertEquals(PairingEncodingType.HEXADECIMAL, options.options?.inputEncodings?.first()?.type)
        assertEquals(6, options.options?.inputEncodings?.first()?.symbolLength)
        assertEquals(PairingEncodingType.NUMERIC, options.options?.outputEncodings?.first()?.type)
        assertEquals(PairingRole.INPUT, options.options?.preferredRole)

        val configuration = TvPairingCodec.decode(
            TvPairingCodec.encode(
                PairingMessage(
                    configuration = PairingConfiguration(
                        PairingEncodingSpec(PairingEncodingType.HEXADECIMAL, 6),
                        PairingRole.INPUT,
                    )
                )
            )
        )
        assertEquals(PairingEncodingType.HEXADECIMAL, configuration.configuration?.encoding?.type)
        assertEquals(PairingRole.INPUT, configuration.configuration?.clientRole)

        val configurationAck = TvPairingCodec.decode(
            TvPairingCodec.encode(PairingMessage(configurationAck = true))
        )
        assertTrue(configurationAck.configurationAck)

        val secretBytes = ByteArray(32) { it.toByte() }
        val secret = TvPairingCodec.decode(
            TvPairingCodec.encode(PairingMessage(secret = secretBytes))
        )
        assertArrayEquals(secretBytes, secret.secret)

        val secretAck = TvPairingCodec.decode(
            TvPairingCodec.encode(
                PairingMessage(secretAck = byteArrayOf(1, 2, 3), status = 402)
            )
        )
        assertArrayEquals(byteArrayOf(1, 2, 3), secretAck.secretAck)
        assertEquals(402, secretAck.status)
    }

    @Test
    fun `remote configure and handshake messages round-trip`() {
        val configure = TvRemoteCodec.decode(
            TvRemoteCodec.encodeConfigure(
                611,
                RemoteDeviceInfo(model = "Chromecast", vendor = "Google"),
            )
        )
        assertEquals(611, configure.configure?.code1)
        assertEquals("Chromecast", configure.configure?.deviceInfo?.model)
        assertEquals("Google", configure.configure?.deviceInfo?.vendor)
        assertEquals("com.idupi.app", configure.configure?.deviceInfo?.packageName)

        val active = TvRemoteCodec.decode(TvRemoteCodec.encodeSetActive(611))
        assertEquals(611, active.setActive?.active)

        val ping = TvRemoteCodec.decode(TvRemoteCodec.encodePingResponse(77))
        assertEquals(77, ping.pingResponse?.val1)

        val key = TvRemoteCodec.decode(
            TvRemoteCodec.encodeKeyInject(TvKeys.HOME, TvRemoteCodec.DIRECTION_SHORT)
        )
        assertEquals(TvKeys.HOME, key.keyInject?.keyCode)
        assertEquals(TvRemoteCodec.DIRECTION_SHORT, key.keyInject?.direction)

        val link = TvRemoteCodec.decode(
            TvRemoteCodec.encodeAppLink("https://www.youtube.com")
        )
        assertEquals("https://www.youtube.com", link.appLink)
    }

    @Test
    fun `remote volume state decodes from field 50`() {
        val raw = ProtoWriter().apply {
            message(50) {
                int32(6, 100)
                int32(7, 15)
                bool(8, true)
            }
        }.toByteArray()
        val volume = TvRemoteCodec.decode(raw).setVolumeLevel
        assertEquals(100, volume?.max)
        assertEquals(15, volume?.level)
        assertEquals(true, volume?.muted)
    }

    @Test
    fun `remote messages from the tv decode`() {
        val raw = ProtoWriter().apply {
            message(1) {
                int32(1, 640)
                message(2) { string(1, "TV") }
            }
        }.toByteArray()
        assertEquals(640, TvRemoteCodec.decode(raw).configure?.code1)

        val setActive = ProtoWriter().apply { message(2) { int32(1, 611) } }.toByteArray()
        assertEquals(611, TvRemoteCodec.decode(setActive).setActive?.active)

        val ping = ProtoWriter().apply { message(8) { int32(1, 5); int32(2, 6) } }.toByteArray()
        assertEquals(5, TvRemoteCodec.decode(ping).pingRequest?.val1)
        assertEquals(6, TvRemoteCodec.decode(ping).pingRequest?.val2)

        val start = ProtoWriter().apply { message(40) { bool(1, true) } }.toByteArray()
        assertEquals(true, TvRemoteCodec.decode(start).start?.started)

        // Unknown fields are skipped instead of failing the frame.
        val withUnknown = ProtoWriter().apply {
            message(1) { int32(1, 7) }
            int32(99, 42)
        }.toByteArray()
        assertEquals(7, TvRemoteCodec.decode(withUnknown).configure?.code1)
    }

    @Test
    fun `ime batch edit carries the text and caret fields`() {
        val raw = TvRemoteCodec.encodeImeText("hola", imeCounter = 3, fieldCounter = 7)
        val reader = ProtoReader(raw)
        var imeCounter = -1
        var fieldCounter = -1
        var insert = -1
        var start = -1
        var end = -1
        var value: String? = null
        while (reader.hasMore()) {
            val tag = reader.nextTag()
            if (tag ushr 3 != 21) {
                reader.skip(tag and 7)
                continue
            }
            val batch = ProtoReader(reader.readBytes())
            while (batch.hasMore()) {
                val inner = batch.nextTag()
                when (inner ushr 3) {
                    1 -> imeCounter = batch.readVarint().toInt()
                    2 -> fieldCounter = batch.readVarint().toInt()
                    3 -> {
                        val edit = ProtoReader(batch.readBytes())
                        while (edit.hasMore()) {
                            val field = edit.nextTag()
                            when (field ushr 3) {
                                1 -> insert = edit.readVarint().toInt()
                                2 -> {
                                    val status = ProtoReader(edit.readBytes())
                                    while (status.hasMore()) {
                                        val s = status.nextTag()
                                        when (s ushr 3) {
                                            1 -> start = status.readVarint().toInt()
                                            2 -> end = status.readVarint().toInt()
                                            3 -> value = status.readString()
                                            else -> status.skip(s and 7)
                                        }
                                    }
                                }
                                else -> edit.skip(field and 7)
                            }
                        }
                    }
                    else -> batch.skip(inner and 7)
                }
            }
        }
        assertEquals(3, imeCounter)
        assertEquals(7, fieldCounter)
        assertEquals(1, insert)
        assertEquals(4, start)
        assertEquals(4, end)
        assertEquals("hola", value)
    }
}
