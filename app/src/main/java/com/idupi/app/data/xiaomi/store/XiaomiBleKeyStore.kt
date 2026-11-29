package com.idupi.app.data.xiaomi.store

import android.content.Context
import com.idupi.app.data.health.scale.ScaleBindkeyStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/** Decrypted view of [XiaomiBleKeyStore]. */
data class XiaomiBleKeys(
    val defaultKey: ByteArray? = null,
    val byMac: Map<String, ByteArray> = emptyMap(),
) {
    fun keyFor(mac: String?): ByteArray? {
        val normalized = XiaomiBleKeyStore.normalizeMac(mac)
        if (normalized != null) byMac[normalized]?.let { return it }
        return defaultKey
    }
}

@Serializable
private data class XiaomiBleKeysPayload(
    val defaultKey: String? = null,
    val macs: Map<String, String> = emptyMap(),
)

/**
 * Per-MAC BLE beacon key store (16-byte keys), encrypted at rest.
 *
 * The single S200 bindkey from the previous release is migrated on first read
 * as the default key, so the existing "Pesa Xiaomi S200" card keeps working
 * until a MAC-specific key exists. Read API for Salud (T3): [keyForMac] and
 * [loadAll].
 */
class XiaomiBleKeyStore internal constructor(
    private val storage: XiaomiBlobStorage,
    private val loadLegacyKey: () -> ByteArray?,
    private val clearLegacyKey: () -> Unit,
) {

    constructor(context: Context) : this(
        storage = KeystoreBlobStorage(
            file = File(context.noBackupFilesDir, FILE_NAME),
            alias = ALIAS,
        ),
        loadLegacyKey = { ScaleBindkeyStore(context).load() },
        clearLegacyKey = { ScaleBindkeyStore(context).clear() },
    )

    fun loadAll(): XiaomiBleKeys {
        val payload = payload()
        return XiaomiBleKeys(
            defaultKey = payload.defaultKey?.hexToKeyOrNull(),
            byMac = payload.macs.mapNotNull { (mac, key) ->
                key.hexToKeyOrNull()?.let { mac to it }
            }.toMap(),
        )
    }

    fun keyForMac(mac: String?): ByteArray? = loadAll().keyFor(mac)

    /** Saves a key for [mac]; a null or blank MAC stores the default key. */
    fun saveForMac(mac: String?, key: ByteArray): Boolean {
        if (key.size != KEY_BYTES) return false
        val normalized = normalizeMac(mac)
        if (!mac.isNullOrBlank() && normalized == null) return false
        val payload = payload()
        val updated = if (normalized == null) {
            payload.copy(defaultKey = key.toHex())
        } else {
            payload.copy(macs = payload.macs + (normalized to key.toHex()))
        }
        return write(updated)
    }

    fun remove(mac: String?): Boolean {
        val normalized = normalizeMac(mac)
        val payload = payload()
        val updated = if (normalized == null) {
            payload.copy(defaultKey = null)
        } else {
            payload.copy(macs = payload.macs - normalized)
        }
        return write(updated)
    }

    fun clearDefault(): Boolean = write(payload().copy(defaultKey = null))

    fun clear() {
        storage.clear()
    }

    private fun payload(): XiaomiBleKeysPayload {
        val stored = storage.read()
        if (stored != null) {
            return runCatching {
                json.decodeFromString<XiaomiBleKeysPayload>(stored.decodeToString())
            }.getOrDefault(XiaomiBleKeysPayload())
        }
        val legacy = loadLegacyKey() ?: return XiaomiBleKeysPayload()
        val migrated = XiaomiBleKeysPayload(defaultKey = legacy.toHex())
        if (write(migrated)) {
            clearLegacyKey()
        }
        return migrated
    }

    private fun write(payload: XiaomiBleKeysPayload): Boolean =
        storage.write(json.encodeToString(payload).encodeToByteArray())

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToKeyOrNull(): ByteArray? = parseKeyHex(this)

    companion object {
        const val KEY_BYTES = 16
        private const val KEY_HEX_LENGTH = 32
        private const val FILE_NAME = "idupi-xiaomi-ble-keys.bin"
        private const val ALIAS = "idupi-xiaomi-ble-keys"
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses a 32-hex-character beacon key; null when malformed. */
        fun parseKeyHex(value: String): ByteArray? {
            val clean = value.trim()
            if (clean.length != KEY_HEX_LENGTH) return null
            if (!clean.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return runCatching {
                ByteArray(KEY_BYTES) { index ->
                    clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
                }
            }.getOrNull()
        }

        /**
         * Normalizes `AA:BB:CC:DD:EE:FF`, `aa-bb-cc-dd-ee-ff` or bare hex to
         * upper-case colon form; null when the value is not a MAC.
         */
        fun normalizeMac(mac: String?): String? {
            val raw = mac?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val hex = raw.filter { it.isLetterOrDigit() }
            if (hex.length != 12) return null
            if (!hex.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return null
            return hex.uppercase().chunked(2).joinToString(":")
        }
    }
}
