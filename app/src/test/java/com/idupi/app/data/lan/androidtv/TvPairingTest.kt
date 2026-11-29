package com.idupi.app.data.lan.androidtv

import java.math.BigInteger
import java.security.MessageDigest
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** PIN digest and first-byte check from the research notes (fixed vector). */
class TvPairingTest {

    // Two tiny RSA public keys: enough to exercise the magnitude math without
    // generating a key pair, and fixed so the vector never changes.
    private val client: RSAPublicKey = rsa("3233", "17")
    private val server: RSAPublicKey = rsa("3127", "65537")

    /**
     * The JDK KeyFactory refuses RSA moduli under 512 bits, so the fixed
     * "small numbers" are a direct RSAPublicKey implementation. The digest only
     * reads modulus and exponent, exactly like the real handshake.
     */
    private fun rsa(modulus: String, exponent: String): RSAPublicKey =
        object : RSAPublicKey {
            override fun getModulus(): BigInteger = BigInteger(modulus)
            override fun getPublicExponent(): BigInteger = BigInteger(exponent)
            override fun getAlgorithm(): String = "RSA"
            override fun getFormat(): String = "X.509"
            override fun getEncoded(): ByteArray = ByteArray(0)
        }

    @Test
    fun `digest is sha256 over the magnitudes and the nonce`() {
        val expected = MessageDigest.getInstance("SHA-256").apply {
            update(TvPairing.magnitude(client.modulus))
            update(TvPairing.magnitude(client.publicExponent))
            update(TvPairing.magnitude(server.modulus))
            update(TvPairing.magnitude(server.publicExponent))
            update(byteArrayOf(0x12, 0x34))
        }.digest()
        assertArrayEquals(expected, TvPairing.computeDigest("001234", client, server))
        assertEquals(32, expected.size)
    }

    @Test
    fun `the pin first byte is checked before sending`() {
        val digest = TvPairing.computeDigest("001234", client, server)
        val first = "%02x".format(digest[0].toInt() and 0xFF)
        val pin = first + "1234"
        assertArrayEquals(digest, TvPairing.secretForPin(pin, client, server))

        val wrongFirst = (digest[0].toInt() and 0xFF) xor 0xFF
        val wrongPin = "%02x".format(wrongFirst) + "1234"
        try {
            TvPairing.secretForPin(wrongPin, client, server)
            throw AssertionError("expected BadPinException")
        } catch (_: TvPairing.BadPinException) {
            // expected
        }
    }

    @Test
    fun `magnitudes strip the sign byte and keep 65537 minimal`() {
        assertArrayEquals(
            byteArrayOf(0x01, 0x00, 0x01),
            TvPairing.magnitude(BigInteger.valueOf(65537)),
        )
        assertArrayEquals(byteArrayOf(0xFF.toByte()), TvPairing.magnitude(BigInteger.valueOf(255)))
        assertArrayEquals(byteArrayOf(0), TvPairing.magnitude(BigInteger.ZERO))
    }

    @Test
    fun `invalid pins are refused`() {
        assertTrue(TvPairing.isValidPin("0A1B2C"))
        assertTrue(TvPairing.isValidPin("abcdef"))
        assertFalse(TvPairing.isValidPin("12345"))
        assertFalse(TvPairing.isValidPin("12345Z"))
        assertFalse(TvPairing.isValidPin(""))
        assertFalse(TvPairing.isValidPin("0A1B2C3"))
    }
}
