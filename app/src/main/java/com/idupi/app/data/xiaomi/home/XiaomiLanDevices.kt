package com.idupi.app.data.xiaomi.home

import android.content.Context
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice

/** Lan device ids of imported Xiaomi devices: `xiaomi:<did>`. */
object XiaomiLanIds {

    const val PREFIX = "xiaomi:"

    fun of(did: String): String = PREFIX + did

    fun didOf(deviceId: String): String? =
        deviceId.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)?.takeIf { it.isNotBlank() }
}

/**
 * Imported Wi-Fi devices as Hogar entries (T2). They reuse [LanHomeStore] for
 * room/nickname and the guard/`devices` matcher, so a Xiaomi device behaves
 * like any other home device; the `driver` marker tells the UI which control
 * surface to render.
 *
 * BLE devices (`blt.` dids) belong to Salud and the MiBeacon work (T3/T4), not
 * here. A token of zeros means the cloud never gave us a key: the device can
 * only be touched through the cloud (T7), shown as such.
 */
object XiaomiLanDevices {

    const val DRIVER = "xiaomi-miio"

    fun from(stored: List<XiaomiStoredDevice>): List<LanDevice> =
        stored.filter(::isWifi).map { device ->
            LanDevice(
                id = XiaomiLanIds.of(device.did),
                name = device.name.ifBlank { device.model },
                ip = device.ip,
                kind = LanKind.XIAOMI,
                manufacturer = "Xiaomi",
                model = device.model,
                driver = DRIVER,
                driverUntested = true,
                paired = !isCloudOnly(device),
                lastSeenMillis = 0L,
                mac = device.mac.takeIf { it.isNotBlank() },
            )
        }

    fun isWifi(device: XiaomiStoredDevice): Boolean =
        device.did.isNotBlank() && !device.did.startsWith("blt.")

    /** No token, or the all-zero token: local control is impossible. */
    fun isCloudOnly(device: XiaomiStoredDevice): Boolean =
        device.token.length != 32 || device.token.all { it == '0' }
}

/** Real store access for Hogar and the `devices` command. */
class XiaomiHomeCatalog(context: Context) {

    private val store = XiaomiDeviceStore(context.applicationContext)

    fun stored(): List<XiaomiStoredDevice> = store.load()

    fun lanDevices(): List<LanDevice> = XiaomiLanDevices.from(stored())

    fun storedForLanId(deviceId: String): XiaomiStoredDevice? {
        val did = XiaomiLanIds.didOf(deviceId) ?: return null
        return stored().firstOrNull { it.did == did }
    }
}
