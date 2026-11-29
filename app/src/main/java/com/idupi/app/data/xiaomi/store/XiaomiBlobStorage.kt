package com.idupi.app.data.xiaomi.store

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted blob storage for the Xiaomi stores, following ScaleBindkeyStore:
 * an Android Keystore AES-256-GCM key encrypts the payload and writes it to
 * `noBackupFilesDir`, so a USB backup never carries the keys away.
 *
 * The blob layout is version byte + 12-byte IV + ciphertext. Values are never
 * logged and never rendered back to the UI.
 */
interface XiaomiBlobStorage {
    fun read(): ByteArray?
    fun write(bytes: ByteArray): Boolean
    fun clear()
}

internal class KeystoreBlobStorage(
    private val file: File,
    private val alias: String,
) : XiaomiBlobStorage {

    override fun read(): ByteArray? {
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size <= IV_BYTES || bytes[0].toInt() != FORMAT_VERSION.toInt()) return null
            val iv = bytes.copyOfRange(1, 1 + IV_BYTES)
            val encrypted = bytes.copyOfRange(1 + IV_BYTES, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(alias), GCMParameterSpec(128, iv))
            cipher.doFinal(encrypted)
        }.getOrNull()
    }

    override fun write(bytes: ByteArray): Boolean = runCatching {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey(alias))
        val encrypted = cipher.doFinal(bytes)
        file.writeBytes(byteArrayOf(FORMAT_VERSION) + cipher.iv + encrypted)
        true
    }.getOrDefault(false)

    override fun clear() {
        runCatching { file.delete() }
    }

    private fun secretKey(alias: String): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val FORMAT_VERSION: Byte = 1
    }
}
