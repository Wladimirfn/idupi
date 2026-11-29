package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiCloudCrypto
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Base64

/**
 * Signing and encryption vectors from `odd/research/xiaomi-account.md`
 * section 1. Expected values are computed here from the published formulas
 * with JDK MessageDigest and a textbook RC4, not from the implementation.
 */
class XiaomiCloudCryptoTest {

    private val ssecurity = "MDEyMzQ1Njc4OWFiY2RlZg=="
    private val frozenNonce = "qrvM3e7/ABEiMw=="

    @Test
    fun `signed nonce matches the documented vector`() {
        assertEquals(
            "iiqTfOb4R/ivcMiLTQKC4WpEE/llDMfRKFvuf9SXYlc=",
            XiaomiCloudCrypto.signedNonce(ssecurity, frozenNonce),
        )
    }

    @Test
    fun `nonce appends the minute timestamp in big endian`() {
        val random = ByteArray(8) { (it + 1).toByte() }
        val millis = 123_456_789L
        val minutes = millis / 60_000L
        val expected = random + byteArrayOf(
            (minutes ushr 24).toByte(),
            (minutes ushr 16).toByte(),
            (minutes ushr 8).toByte(),
            minutes.toByte(),
        )

        val decoded = Base64.getDecoder().decode(XiaomiCloudCrypto.nonce(millis, random))

        assertArrayEquals(expected, decoded)
    }

    @Test
    fun `rc4 matches the standard vector without drop`() {
        val encrypted = XiaomiCloudCrypto.rc4(
            key = "Key".toByteArray(),
            data = "Plaintext".toByteArray(),
            drop = 0,
        )

        assertEquals("BBF316E8D940AF0AD3", encrypted.toHex())
    }

    @Test
    fun `rc4 with drop 1024 round trips`() {
        val key = ReferenceCrypto.unb64(frozenNonce)
        val plain = "the quick brown fox jumps over the lazy dog".toByteArray()

        val encrypted = XiaomiCloudCrypto.rc4(key, plain)
        val decrypted = XiaomiCloudCrypto.rc4(key, encrypted)

        assertArrayEquals(plain, decrypted)
        assertArrayEquals(plain, ReferenceCrypto.rc4(key, encrypted))
    }

    @Test
    fun `encrypted parameter matches an independent rc4`() {
        val plain = """{"did":"blt.3.abc","pdid":1}"""

        assertEquals(
            ReferenceCrypto.encryptParam(frozenNonce, plain),
            XiaomiCloudCrypto.encryptParam(frozenNonce, plain),
        )
    }

    @Test
    fun `signature concatenates method path ordered params and signed nonce`() {
        val params = listOf(
            "data" to """{"home_owner": 123,"home_id": 456,  "limit": 200}""",
            "rc4_hash__" to "hash-value",
        )

        val expected = ReferenceCrypto.sha1Base64(
            "POST&/v2/home/home_device_list&data=${params[0].second}" +
                "&rc4_hash__=${params[1].second}&$frozenNonce",
        )

        assertEquals(
            expected,
            XiaomiCloudCrypto.signature("POST", "/v2/home/home_device_list", params, frozenNonce),
        )
    }

    @Test
    fun `rc4 hash and signature freeze the documented order`() {
        val data = """{"home_owner": 123,"home_id": 456,  "limit": 200}"""
        val path = "/v2/home/home_device_list"

        val rc4Hash = XiaomiCloudCrypto.signature("POST", path, listOf("data" to data), frozenNonce)
        val expectedHash = ReferenceCrypto.sha1Base64("POST&$path&data=$data&$frozenNonce")
        assertEquals(expectedHash, rc4Hash)

        val encryptedData = XiaomiCloudCrypto.encryptParam(frozenNonce, data)
        val encryptedHash = XiaomiCloudCrypto.encryptParam(frozenNonce, rc4Hash)
        assertEquals(ReferenceCrypto.encryptParam(frozenNonce, data), encryptedData)

        val expectedSignature = ReferenceCrypto.sha1Base64(
            "POST&$path&data=$encryptedData&rc4_hash__=$encryptedHash&$frozenNonce",
        )
        assertEquals(
            expectedSignature,
            XiaomiCloudCrypto.signature(
                "POST",
                path,
                listOf("data" to encryptedData, "rc4_hash__" to encryptedHash),
                frozenNonce,
            ),
        )
    }

    @Test
    fun `response decryption recovers the json`() {
        val json = """{"code":0,"result":{"homelist":[]}}"""
        val body = ReferenceCrypto.b64(
            ReferenceCrypto.rc4(ReferenceCrypto.unb64(frozenNonce), json.toByteArray()),
        )

        assertEquals(json, XiaomiCloudCrypto.decryptParam(frozenNonce, body))
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02X".format(it) }
}
