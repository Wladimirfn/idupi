package com.idupi.app.data.xiaomi.store

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

/**
 * One imported Xiaomi device, encrypted at rest. `room` is reserved for Hogar
 * (T2); `home` keeps the cloud home name or id.
 */
@Serializable
data class XiaomiStoredDevice(
    val did: String,
    val name: String,
    val model: String,
    val mac: String,
    val ip: String,
    val token: String,
    val home: String,
    val room: String? = null,
) {
    /** The device token is a credential: never print it. */
    override fun toString(): String =
        "XiaomiStoredDevice(did=$did, name=$name, model=$model, hasToken=${token.isNotBlank()})"
}

/**
 * Encrypted device list imported from a linked account or the extractor text.
 * Upserts merge by `did`, so importing again refreshes names and tokens without
 * duplicating rows. Read API for Hogar (T2) and Salud (T3): [load].
 */
class XiaomiDeviceStore internal constructor(
    private val storage: XiaomiBlobStorage,
) {

    constructor(context: Context) : this(
        KeystoreBlobStorage(
            file = File(context.noBackupFilesDir, FILE_NAME),
            alias = ALIAS,
        ),
    )

    fun load(): List<XiaomiStoredDevice> {
        val bytes = storage.read() ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<XiaomiStoredDevice>>(bytes.decodeToString())
        }.getOrDefault(emptyList())
    }

    fun save(devices: List<XiaomiStoredDevice>): Boolean =
        storage.write(json.encodeToString(devices).encodeToByteArray())

    fun upsert(devices: List<XiaomiStoredDevice>): Boolean {
        if (devices.isEmpty()) return true
        val merged = (load() + devices).associateBy { it.did }.values.toList()
        return save(merged)
    }

    fun remove(did: String): Boolean = save(load().filterNot { it.did == did })

    fun clear() {
        storage.clear()
    }

    private companion object {
        const val FILE_NAME = "idupi-xiaomi-devices.bin"
        const val ALIAS = "idupi-xiaomi-devices"
        val json = Json { ignoreUnknownKeys = true }
    }
}
