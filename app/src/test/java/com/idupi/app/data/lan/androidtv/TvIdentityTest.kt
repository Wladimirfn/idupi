package com.idupi.app.data.lan.androidtv

import com.idupi.app.data.phone.shell.AdbIdentity
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The persisted client identity the TV pairs with (T2). */
class TvIdentityTest {

    @Test
    fun `generated identity is rsa-2048 with the IDUPI subject and san`() {
        val credentials = TvIdentity.generate()
        val certificate = credentials.certificate
        val publicKey = certificate.publicKey as RSAPublicKey
        assertEquals(2048, publicKey.modulus.bitLength())
        assertEquals(65537, publicKey.publicExponent.toInt())
        assertTrue(certificate.subjectX500Principal.name.contains("CN=IDUPI"))
        assertTrue(certificate.subjectAlternativeNames.any { names ->
            names.any { it == "IDUPI" }
        })
        certificate.checkValidity()
        assertTrue(AdbIdentity.certificateMatchesKey(certificate, credentials.privateKey))
        assertTrue(credentials.privateKey is RSAPrivateKey)
    }

    @Test
    fun `two generations are different keys`() {
        val first = TvIdentity.generate()
        val second = TvIdentity.generate()
        assertTrue(
            !first.certificate.publicKey.encoded.contentEquals(second.certificate.publicKey.encoded)
        )
    }
}
