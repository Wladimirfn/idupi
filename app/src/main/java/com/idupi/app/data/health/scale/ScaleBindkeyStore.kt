package com.idupi.app.data.health.scale

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypted-at-rest bindkey storage (polish round T6).
 *
 * The 16-byte key is encrypted with an Android Keystore AES-256-GCM key and
 * written to `noBackupFilesDir`, so a USB backup never carries the key away.
 * The key value is never logged and never rendered back to the UI.
 */
class ScaleBindkeyStore(context: Context) {

    private val file = File(context.noBackupFilesDir, FILE_NAME)

    fun hasKey(): Boolean = file.isFile && file.length() > IV_BYTES + 1

    /** Stores one bindkey; false when Keystore or the file write fails. */
    fun save(bindkey: ByteArray): Boolean {
        if (bindkey.size != BINDKEY_BYTES) return false
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(bindkey)
            file.writeBytes(byteArrayOf(FORMAT_VERSION) + cipher.iv + encrypted)
            true
        }.getOrDefault(false)
    }

    /** The stored key, or null when absent/corrupt/undecryptable. */
    fun load(): ByteArray? {
        if (!file.isFile) return null
        return runCatching {
            val bytes = file.readBytes()
            if (bytes.size <= IV_BYTES || bytes[0].toInt() != FORMAT_VERSION.toInt()) return null
            val iv = bytes.copyOfRange(1, 1 + IV_BYTES)
            val encrypted = bytes.copyOfRange(1 + IV_BYTES, bytes.size)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            cipher.doFinal(encrypted).takeIf { it.size == BINDKEY_BYTES }
        }.getOrNull()
    }

    fun clear() {
        runCatching { file.delete() }
    }

    private fun secretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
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
        const val ALIAS = "idupi-scale-bindkey"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FILE_NAME = "idupi-scale-bindkey.bin"
        const val BINDKEY_BYTES = 16
        const val IV_BYTES = 12
        const val FORMAT_VERSION: Byte = 1
    }
}
