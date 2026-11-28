package com.idupi.app.data.xiaomi.cloud

import java.security.MessageDigest
import java.util.Base64

/**
 * Signed MIoT cloud call primitives, ported from Xiaomi-cloud-tokens-extractor
 * v1.5.1 (MIT, see `assets/third_party_notices.txt`):
 *
 * - nonce = base64(8 random bytes || u32 big-endian minutes since epoch);
 * - signed_nonce = base64(SHA-256(base64d(ssecurity) || base64d(nonce)));
 * - rc4_hash__ = base64(SHA-1("POST&<path>&<ordered k=v>&<signed_nonce>"));
 * - every parameter is RC4-encrypted with the signed nonce after dropping the
 *   first 1024 keystream bytes;
 * - signature = base64(SHA-1("POST&<path>&<encrypted ordered k=v>&<signed_nonce>"));
 * - the response body is base64 of RC4 ciphertext with the same key.
 *
 * Parameter order is part of the signature and must be preserved.
 */
object XiaomiCloudCrypto {

    const val RC4_DROP_BYTES = 1024

    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    fun base64(bytes: ByteArray): String = encoder.encodeToString(bytes)

    fun base64Decode(value: String): ByteArray = decoder.decode(value.trim())

    /** 8 fresh random bytes plus the minute timestamp, as the extractor builds it. */
    fun nonce(millis: Long, random: ByteArray): String {
        require(random.size == RANDOM_BYTES) { "nonce requires $RANDOM_BYTES random bytes" }
        val minutes = millis / 60_000L
        val timestamp = byteArrayOf(
            (minutes ushr 24).toByte(),
            (minutes ushr 16).toByte(),
            (minutes ushr 8).toByte(),
            minutes.toByte(),
        )
        return base64(random + timestamp)
    }

    fun signedNonce(ssecurity: String, nonce: String): String =
        base64(digest("SHA-256", base64Decode(ssecurity) + base64Decode(nonce)))

    /**
     * RC4 with the extractor's keystream drop. Encryption and decryption are the
     * same operation.
     */
    fun rc4(key: ByteArray, data: ByteArray, drop: Int = RC4_DROP_BYTES): ByteArray {
        require(key.isNotEmpty()) { "RC4 key must not be empty" }
        val state = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + state[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val swap = state[i]
            state[i] = state[j]
            state[j] = swap
        }

        val output = ByteArray(data.size)
        var i = 0
        j = 0
        for (position in 0 until drop + data.size) {
            i = (i + 1) and 0xFF
            j = (j + state[i]) and 0xFF
            val swap = state[i]
            state[i] = state[j]
            state[j] = swap
            val keyByte = state[(state[i] + state[j]) and 0xFF]
            if (position >= drop) {
                val index = position - drop
                output[index] = (data[index].toInt() xor keyByte).toByte()
            }
        }
        return output
    }

    fun encryptParam(signedNonce: String, value: String): String =
        base64(rc4(base64Decode(signedNonce), value.toByteArray(Charsets.UTF_8)))

    fun decryptParam(signedNonce: String, value: String): String =
        String(rc4(base64Decode(signedNonce), base64Decode(value)), Charsets.UTF_8)

    /** Both rc4_hash__ and signature use the same concatenation, in order. */
    fun signature(
        method: String,
        path: String,
        params: List<Pair<String, String>>,
        signedNonce: String,
    ): String {
        val builder = StringBuilder(method.uppercase())
            .append('&')
            .append(path)
        for ((name, value) in params) {
            builder.append('&').append(name).append('=').append(value)
        }
        builder.append('&').append(signedNonce)
        return base64(digest("SHA-1", builder.toString().toByteArray(Charsets.UTF_8)))
    }

    private fun digest(algorithm: String, input: ByteArray): ByteArray =
        MessageDigest.getInstance(algorithm).apply { update(input) }.digest()

    private const val RANDOM_BYTES = 8
}
