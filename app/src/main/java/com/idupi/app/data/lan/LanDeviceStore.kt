package com.idupi.app.data.lan

import android.content.Context
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Last-known LAN devices (lan-devices T1), persisted as JSON in app-private
 * preferences. These rows are not secrets; the pairing key lives in the LG
 * driver's no-backup store. A corrupt value reads as an empty list.
 */
class LanDeviceStore(context: Context) {

    private val preferences = context.applicationContext
        .getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    private val json = Json { ignoreUnknownKeys = true }

    @Synchronized
    fun load(): List<LanDevice> {
        val raw = preferences.getString(KEY_DEVICES, null) ?: return emptyList()
        val decoded = runCatching {
            json.decodeFromString(ListSerializer(LanDevice.serializer()), raw)
        }.getOrDefault(emptyList())
        return decoded
            .filter { it.id.isNotBlank() && it.ip.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.id }
            .take(LanRegistry.MAX_DEVICES)
    }

    @Synchronized
    fun save(devices: List<LanDevice>) {
        val encoded = runCatching {
            json.encodeToString(
                ListSerializer(LanDevice.serializer()),
                devices.take(LanRegistry.MAX_DEVICES),
            )
        }.getOrNull() ?: return
        preferences.edit().putString(KEY_DEVICES, encoded).apply()
    }

    @Synchronized
    fun markPaired(id: String, paired: Boolean, mac: String? = null) {
        val devices = load()
        var changed = false
        val updated = devices.map { device ->
            if (device.id != id) return@map device
            val next = device.copy(
                paired = paired,
                mac = mac?.takeIf { it.isNotBlank() } ?: device.mac,
            )
            if (next != device) changed = true
            next
        }
        if (changed) save(updated)
    }

    private companion object {
        const val PREFERENCES_NAME = "idupi_lan"
        const val KEY_DEVICES = "devices"
    }
}
