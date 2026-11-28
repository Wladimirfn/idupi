package com.idupi.app.data.lan.androidtv

import com.idupi.app.data.phone.shell.AdbIdentity
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date
import java.util.concurrent.TimeUnit
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x509.Extension
import org.bouncycastle.asn1.x509.GeneralName
import org.bouncycastle.asn1.x509.GeneralNames
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.jce.provider.BouncyCastleProvider
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

/** The TLS client identity the TV pairs with IDUPI. */
data class TvCredentials(
    val privateKey: PrivateKey,
    val certificate: X509Certificate,
)

/**
 * RSA-2048 client identity for Remote v2 (lan-devices T2): self-signed X.509,
 * SHA-256, subject CN=IDUPI and a DNS SAN with the same name, exactly as the
 * reference implementation. Built with the BouncyCastle dependency already
 * present for the adb key, so no new library is added.
 */
internal object TvIdentity {

    private const val KEY_ALGORITHM = "RSA"
    private const val KEY_SIZE_BITS = 2048
    private const val CERTIFICATE_SUBJECT = "CN=IDUPI"
    private const val CERTIFICATE_SIGNATURE = "SHA256withRSA"
    private const val VALIDITY_DAYS = 3650L
    private val BC_PROVIDER = BouncyCastleProvider()

    fun generate(): TvCredentials {
        val generator = KeyPairGenerator.getInstance(KEY_ALGORITHM)
        generator.initialize(KEY_SIZE_BITS, SecureRandom())
        return fromKeyPair(generator.generateKeyPair())
    }

    fun fromKeyPair(keyPair: KeyPair): TvCredentials =
        TvCredentials(keyPair.private, buildCertificate(keyPair))

    private fun buildCertificate(keyPair: KeyPair): X509Certificate {
        val subject = X500Name(CERTIFICATE_SUBJECT)
        val now = System.currentTimeMillis()
        val serial = BigInteger(64, SecureRandom()).abs().max(BigInteger.ONE)
        val signer = JcaContentSignerBuilder(CERTIFICATE_SIGNATURE)
            .setProvider(BC_PROVIDER)
            .build(keyPair.private)
        val builder = JcaX509v3CertificateBuilder(
            subject,
            serial,
            Date(now - TimeUnit.DAYS.toMillis(1)),
            Date(now + TimeUnit.DAYS.toMillis(VALIDITY_DAYS)),
            subject,
            keyPair.public,
        )
        builder.addExtension(
            Extension.subjectAlternativeName,
            false,
            GeneralNames(GeneralName(GeneralName.dNSName, "IDUPI")),
        )
        val holder = builder.build(signer)
        return holder.encoded.inputStream().use { stream ->
            CertificateFactory.getInstance("X.509")
                .generateCertificate(stream) as X509Certificate
        }
    }
}

/**
 * Persisted client identity for the Android TV driver, in
 * `noBackupFilesDir/lan/androidtv/` (PKCS#8 key + DER certificate). A missing
 * or unreadable pair is regenerated once; the caller clears the TV pins because
 * the TV would otherwise reject the new identity.
 */
class TvIdentityStore(context: android.content.Context) {

    private val directory = java.io.File(context.applicationContext.noBackupFilesDir, DIRECTORY)
    private val keyFile = java.io.File(directory, KEY_FILE)
    private val certificateFile = java.io.File(directory, CERTIFICATE_FILE)
    private val lock = Any()

    data class Loaded(val credentials: TvCredentials, val regenerated: Boolean)

    fun loadOrCreate(): Loaded = synchronized(lock) {
        if (keyFile.isFile && certificateFile.isFile) {
            runCatching { read() }.getOrNull()?.let { return Loaded(it, regenerated = false) }
        }
        keyFile.delete()
        certificateFile.delete()
        val fresh = TvIdentity.generate()
        write(fresh)
        return Loaded(fresh, regenerated = true)
    }

    private fun read(): TvCredentials {
        val privateKey = KeyFactory.getInstance("RSA")
            .generatePrivate(PKCS8EncodedKeySpec(keyFile.readBytes()))
        val certificate = certificateFile.inputStream().use { stream ->
            CertificateFactory.getInstance("X.509").generateCertificate(stream) as X509Certificate
        }
        if (!AdbIdentity.certificateMatchesKey(certificate, privateKey)) {
            throw java.io.IOException("la identidad no coincide")
        }
        return TvCredentials(privateKey, certificate)
    }

    private fun write(credentials: TvCredentials) {
        directory.mkdirs()
        keyFile.writeBytes(credentials.privateKey.encoded)
        certificateFile.writeBytes(credentials.certificate.encoded)
    }

    private companion object {
        const val DIRECTORY = "lan/androidtv"
        const val KEY_FILE = "client.pk8"
        const val CERTIFICATE_FILE = "client.der"
    }
}
