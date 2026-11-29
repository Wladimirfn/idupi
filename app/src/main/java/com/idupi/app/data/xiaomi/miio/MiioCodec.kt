package com.idupi.app.data.xiaomi.miio

import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/** One parsed miIO header; [did] and [stamp] are unsigned 32-bit values. */
data class MiioHello(
    val did: Long,
    val stamp: Long,
    /** Present only on the hello reply of an unprovisioned device. */
    val token: ByteArray? = null,
)

/** Body of a decrypted miIO packet. */
sealed interface MiioParse {
    data class Ok(val did: Long, val stamp: Long, val body: String) : MiioParse

    /** The 16-byte MD5 did not match: the token is wrong or the packet is not ours. */
    data object ChecksumMismatch : MiioParse

    data class Malformed(val reason: String) : MiioParse
}

/**
 * miIO binary protocol, clean-room from the public description in
 * `odd/research/xiaomi-account.md` §2 (python-miio and OpenMiHome are GPL,
 * used as reference only).
 *
 * Header, 32 bytes big endian: magic `0x2131`, total length, unknown (0; the
 * hello uses `0xFFFFFFFF`), did, stamp, 16-byte MD5 checksum. Then the AES-128
 * CBC body.
 *
 * Crypto: `key = MD5(token)`, `iv = MD5(key || token)`, PKCS#7 over
 * `json + 0x00`, and `checksum = MD5(header[0..16] || token || ciphertext)`.
 *
 * The body is sent with ONE PKCS#7 pass. The 96-byte vector in the research
 * document has two (its ciphertext decrypts to the body, the 0x00 and a full
 * extra padding block), which no device accepts; [MiioCodecTest] pins both the
 * document fields that are correct and the corrected packet.
 */
object MiioCodec {

    const val PORT = 54321
    const val HEADER_BYTES = 32
    const val TOKEN_BYTES = 16
    const val MAGIC = 0x2131
    const val HELLO_UNKNOWN = 0xFFFFFFFFL
    const val HELLO_RESPONSE_BYTES = 32

    /** Parses the 32-hex token; null when the text is not 16 bytes of hex. */
    fun tokenBytes(tokenHex: String): ByteArray? {
        if (tokenHex.length != TOKEN_BYTES * 2) return null
        val bytes = ByteArray(TOKEN_BYTES)
        for (index in 0 until TOKEN_BYTES) {
            val high = tokenHex[index * 2].digitToIntOrNull(16) ?: return null
            val low = tokenHex[index * 2 + 1].digitToIntOrNull(16) ?: return null
            bytes[index] = ((high shl 4) or low).toByte()
        }
        return bytes
    }

    /** A token the cloud filled in: 16 bytes that are not all zero. */
    fun isUsableToken(token: ByteArray): Boolean = token.size == TOKEN_BYTES && token.any { it.toInt() != 0 }

    fun key(token: ByteArray): ByteArray = md5(token)

    fun iv(key: ByteArray, token: ByteArray): ByteArray = md5(key + token)

    /** `MD5(header[0..16] || token || ciphertext)`, the 16 bytes at offset 16. */
    fun checksum(header: ByteArray, token: ByteArray, ciphertext: ByteArray): ByteArray {
        require(header.size == 16) { "header must be 16 bytes" }
        return md5(header + token + ciphertext)
    }

    /** PKCS#7 with the miIO rule that a multiple of 16 always gains a block. */
    fun pad(data: ByteArray): ByteArray {
        val padding = BLOCK_BYTES - (data.size % BLOCK_BYTES)
        return data + ByteArray(padding) { padding.toByte() }
    }

    /** Builds one request [json] for [did] with the session [stamp]. */
    fun build(token: ByteArray, did: Long, stamp: Long, json: String): ByteArray {
        require(token.size == TOKEN_BYTES) { "token must be 16 bytes" }
        val payload = pad(json.toByteArray(Charsets.UTF_8) + ByteArray(1))
        val ciphertext = aes(Cipher.ENCRYPT_MODE, token, payload)
        val length = HEADER_BYTES + ciphertext.size
        require(length <= 0xFFFF) { "packet too large" }
        val header = ByteArray(16)
        writeU16(header, 0, MAGIC)
        writeU16(header, 2, length)
        writeU32(header, 4, 0)
        writeU32(header, 8, did)
        writeU32(header, 12, stamp)
        return header + checksum(header, token, ciphertext) + ciphertext
    }

    /** Parses a reply packet and verifies its checksum before decrypting. */
    fun parse(packet: ByteArray, token: ByteArray): MiioParse {
        if (packet.size < HEADER_BYTES) return MiioParse.Malformed("paquete corto")
        if (readU16(packet, 0) != MAGIC) return MiioParse.Malformed("magic inválido")
        val length = readU16(packet, 2)
        // The header owns the datagram: a trailing byte is not a longer packet.
        if (length != packet.size) {
            return MiioParse.Malformed("longitud inválida")
        }
        if (length == HELLO_RESPONSE_BYTES) return MiioParse.Malformed("respuesta sin cuerpo")
        val header = packet.copyOfRange(0, 16)
        val ciphertext = packet.copyOfRange(HEADER_BYTES, length)
        if (!MessageDigest.isEqual(checksum(header, token, ciphertext), packet.copyOfRange(16, 32))) {
            return MiioParse.ChecksumMismatch
        }
        val body = decryptBody(packet, token)?.toString(Charsets.UTF_8)
            ?: return MiioParse.Malformed("cifrado inválido")
        return MiioParse.Ok(readU32(packet, 8), readU32(packet, 12), body)
    }

    /**
     * Decrypts and unpads the body, or null when the bytes are not a valid
     * CBC/PKCS#7 payload. The checksum is NOT verified here.
     */
    fun decryptBody(packet: ByteArray, token: ByteArray): ByteArray? {
        if (packet.size <= HEADER_BYTES || token.size != TOKEN_BYTES) return null
        val ciphertext = packet.copyOfRange(HEADER_BYTES, packet.size)
        if (ciphertext.size % BLOCK_BYTES != 0) return null
        return runCatching {
            val padded = aes(Cipher.DECRYPT_MODE, token, ciphertext)
            val padding = padded.last().toInt() and 0xff
            if (padding !in 1..BLOCK_BYTES) return null
            if (padded.takeLast(padding).any { (it.toInt() and 0xff) != padding }) return null
            val body = padded.copyOfRange(0, padded.size - padding)
            body.dropLastWhile { it == 0.toByte() }.toByteArray()
        }.getOrNull()
    }

    /** The 32-byte discovery datagram: `2131 0020` then 28 x `ff`. */
    fun hello(): ByteArray {
        val packet = ByteArray(HELLO_RESPONSE_BYTES) { 0xff.toByte() }
        writeU16(packet, 0, MAGIC)
        writeU16(packet, 2, HELLO_RESPONSE_BYTES)
        writeU32(packet, 4, HELLO_UNKNOWN)
        return packet
    }

    /**
     * Reads a hello reply. The token is present only when the device is not
     * provisioned; it is never logged.
     */
    fun parseHello(packet: ByteArray): MiioHello? {
        if (packet.size != HELLO_RESPONSE_BYTES || readU16(packet, 0) != MAGIC) return null
        val did = readU32(packet, 8)
        if (did == 0L) return null
        val rawToken = packet.copyOfRange(16, 32)
        val token = rawToken.takeIf { candidate ->
            candidate.any { (it.toInt() and 0xff) != 0xff } && candidate.any { it.toInt() != 0 }
        }
        return MiioHello(did = did, stamp = readU32(packet, 12), token = token)
    }

    internal fun readU16(source: ByteArray, offset: Int): Int =
        ((source[offset].toInt() and 0xff) shl 8) or (source[offset + 1].toInt() and 0xff)

    internal fun readU32(source: ByteArray, offset: Int): Long =
        ((source[offset].toLong() and 0xff) shl 24) or
            ((source[offset + 1].toLong() and 0xff) shl 16) or
            ((source[offset + 2].toLong() and 0xff) shl 8) or
            (source[offset + 3].toLong() and 0xff)

    internal fun writeU16(target: ByteArray, offset: Int, value: Int) {
        target[offset] = ((value shr 8) and 0xff).toByte()
        target[offset + 1] = (value and 0xff).toByte()
    }

    internal fun writeU32(target: ByteArray, offset: Int, value: Long) {
        for (index in 0 until 4) {
            target[offset + index] = ((value shr (24 - index * 8)) and 0xff).toByte()
        }
    }

    private fun aes(mode: Int, token: ByteArray, data: ByteArray): ByteArray {
        val key = key(token)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(mode, SecretKeySpec(key, "AES"), IvParameterSpec(iv(key, token)))
        return cipher.doFinal(data)
    }

    private fun md5(data: ByteArray): ByteArray = MessageDigest.getInstance("MD5").digest(data)

    private const val BLOCK_BYTES = 16
}
