package com.idupi.app.data.xiaomi.miio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * miIO packet codec against the vector in `odd/research/xiaomi-account.md` §2:
 * token `00112233445566778899aabbccddeeff`, did `0x12345678`, stamp
 * `0x6553f100`, body `{"id":1,"method":"miIO.info","params":[]}`.
 *
 * The research document records a 96-byte packet. Decrypting its ciphertext
 * with the documented key/iv yields the body, the 0x00 and SIX 0x06 padding
 * bytes, then one more full 0x10 padding block: the vector was computed with
 * PKCS#7 applied twice. python-miio (`Utils.encrypt`) and every real device
 * use ONE PKCS#7 pass over `json + 0x00`, so the same inputs produce an
 * 80-byte packet. Everything that is padding-independent (key, iv, the header
 * and the MD5 checksum formula) is pinned against the document byte for byte;
 * [MiioCodecTest] also pins the corrected 80-byte packet and the double
 * padding of the document so the discrepancy can never come back silently.
 */
class MiioCodecTest {

    private val tokenHex = "00112233445566778899aabbccddeeff"
    private val token = requireNotNull(MiioCodec.tokenBytes(tokenHex))
    private val body = """{"id":1,"method":"miIO.info","params":[]}"""
    private val did = 0x12345678L
    private val stamp = 0x6553f100L

    /** The packet exactly as printed in the research document. */
    private val researchPacket = hex(
        "2131006000000000123456786553f100" +
            "df680d8158c34b035a6aadbb6491e2d3" +
            "a5516ec6151955dc2bb2d43e7c84c18352a39a7f22fd2903d282a5783c6d56ac" +
            "d8b5de0116c0ebf35983dd023f849c9798a6f05032338a3d1dd81a460d937cca",
    )

    @Test
    fun `key and iv match the research vector`() {
        val key = MiioCodec.key(token)
        val iv = MiioCodec.iv(key, token)
        assertEquals("6e8311168ee16d6aa1aa48c64145003c", key.toHex())
        assertEquals("6f434fa9acd75da73e5fb999f641cda2", iv.toHex())
    }

    @Test
    fun `build writes the documented header and checksum`() {
        val packet = MiioCodec.build(token, did, stamp, body)

        // 32-byte header + one PKCS#7 block set: 41-byte JSON + 0x00 -> 48.
        assertEquals(80, packet.size)
        assertEquals("2131", packet.copyOfRange(0, 2).toHex())
        assertEquals("0050", packet.copyOfRange(2, 4).toHex())
        assertEquals("00000000", packet.copyOfRange(4, 8).toHex())
        assertEquals("12345678", packet.copyOfRange(8, 12).toHex())
        assertEquals("6553f100", packet.copyOfRange(12, 16).toHex())

        val ciphertext = packet.copyOfRange(32, packet.size)
        assertEquals(
            MiioCodec.checksum(packet.copyOfRange(0, 16), token, ciphertext).toHex(),
            packet.copyOfRange(16, 32).toHex(),
        )
    }

    @Test
    fun `the research checksum formula is reproduced on the document packet`() {
        val header = researchPacket.copyOfRange(0, 16)
        val ciphertext = researchPacket.copyOfRange(32, researchPacket.size)
        assertEquals(
            "df680d8158c34b035a6aadbb6491e2d3",
            MiioCodec.checksum(header, token, ciphertext).toHex(),
        )
    }

    @Test
    fun `the document packet carries a second padding layer`() {
        val inner = requireNotNull(MiioCodec.decryptBody(researchPacket, token))
        val expected = body.toByteArray() + ByteArray(1) + ByteArray(6) { 0x06 }
        assertArrayEquals(expected, inner)
        // One PKCS#7 pass over json+0x00 is the device format.
        val single = MiioCodec.pad(body.toByteArray() + ByteArray(1))
        assertEquals(48, single.size)
        val built = MiioCodec.build(token, did, stamp, body)
        assertEquals(single.size, built.size - MiioCodec.HEADER_BYTES)
    }

    @Test
    fun `parse returns the body of a built packet`() {
        val parsed = MiioCodec.parse(MiioCodec.build(token, did, stamp, body), token)
        assertTrue(parsed is MiioParse.Ok)
        parsed as MiioParse.Ok
        assertEquals(did, parsed.did)
        assertEquals(stamp, parsed.stamp)
        assertEquals(body, parsed.body)
    }

    @Test
    fun `parse reports a checksum mismatch without touching the body`() {
        val packet = MiioCodec.build(token, did, stamp, body)
        packet[40] = (packet[40].toInt() xor 0x01).toByte()
        assertEquals(MiioParse.ChecksumMismatch, MiioCodec.parse(packet, token))
    }

    @Test
    fun `a different token is rejected as a checksum mismatch`() {
        val other = requireNotNull(MiioCodec.tokenBytes("ffeeddccbbaa99887766554433221100"))
        val packet = MiioCodec.build(token, did, stamp, body)
        assertEquals(MiioParse.ChecksumMismatch, MiioCodec.parse(packet, other))
    }

    @Test
    fun `malformed packets are refused`() {
        assertTrue(MiioCodec.parse(ByteArray(0), token) is MiioParse.Malformed)
        assertTrue(MiioCodec.parse(ByteArray(31), token) is MiioParse.Malformed)
        val badMagic = MiioCodec.build(token, did, stamp, body)
        badMagic[0] = 0x22
        assertTrue(MiioCodec.parse(badMagic, token) is MiioParse.Malformed)
        val badLength = MiioCodec.build(token, did, stamp, body)
        badLength[3] = 0x00
        assertTrue(MiioCodec.parse(badLength, token) is MiioParse.Malformed)
    }

    @Test
    fun `the declared length must match the datagram exactly`() {
        val packet = MiioCodec.build(token, did, stamp, body)
        val trailing = packet + ByteArray(16) { 0x41 }
        val parsed = MiioCodec.parse(trailing, token)
        assertTrue(parsed is MiioParse.Malformed)
        assertEquals("longitud inválida", (parsed as MiioParse.Malformed).reason)
    }

    @Test
    fun `the research packet with valid checksum is not a decodable body`() {
        // Checksum passes; the extra padding block leaves trailing 0x06 bytes,
        // so what comes out is not the JSON. Pins the document defect.
        val parsed = MiioCodec.parse(researchPacket, token)
        assertTrue(parsed is MiioParse.Ok)
        val text = (parsed as MiioParse.Ok).body
        assertTrue(text.startsWith(body))
        assertEquals(body.length + 7, text.length)
    }

    @Test
    fun `padding always adds a full block when the body is aligned`() {
        val aligned = ByteArray(15) { 'x'.code.toByte() } + byteArrayOf(0)
        assertEquals(32, MiioCodec.pad(aligned).size)
        assertEquals(16, MiioCodec.pad(aligned).last().toInt())
    }

    @Test
    fun `hello is the 32 byte discovery datagram`() {
        val hello = MiioCodec.hello()
        assertEquals(32, hello.size)
        assertEquals("21310020", hello.copyOfRange(0, 4).toHex())
        assertArrayEquals(ByteArray(28) { 0xff.toByte() }, hello.copyOfRange(4, 32))
    }

    @Test
    fun `hello replies expose did stamp and an optional token`() {
        val reply = hex(
            "2131002000000000123456786553f100" +
                "ffffffffffffffffffffffffffffffff",
        )
        val info = requireNotNull(MiioCodec.parseHello(reply))
        assertEquals(did, info.did)
        assertEquals(stamp, info.stamp)
        assertNull(info.token)

        val fresh = reply.copyOf()
        for (i in 16 until 32) fresh[i] = (0x00A0 + i).toByte()
        val withToken = requireNotNull(MiioCodec.parseHello(fresh))
        assertNotNull(withToken.token)
        assertEquals(16, requireNotNull(withToken.token).size)

        assertEquals(null, MiioCodec.parseHello(ByteArray(31)))
    }

    @Test
    fun `tokens must be 32 hex characters`() {
        assertNull(MiioCodec.tokenBytes(""))
        assertNull(MiioCodec.tokenBytes("00112233445566778899aabbccddee"))
        assertNull(MiioCodec.tokenBytes("00112233445566778899aabbccddeefg"))
        assertNull(MiioCodec.tokenBytes("00000000000000000000000000000000")?.takeIf {
            MiioCodec.isUsableToken(it)
        })
        assertNotNull(MiioCodec.tokenBytes(tokenHex))
    }

    private companion object {
        fun hex(value: String): ByteArray =
            ByteArray(value.length / 2) { index ->
                value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
            }

        fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
