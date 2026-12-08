package com.idupi.app.data.lan

import java.util.Locale

/**
 * Devices found on the Wi-Fi that still need a link before IDUPI can control
 * them (Hogar, C1).
 *
 * [LanRepository.devices] already marks as paired every device whose driver
 * needs no link step (Roku, Shelly, WLED), so `driver != null && !paired` is
 * exactly "waiting for the owner to tap Vincular". Imported Xiaomi appliances
 * are excluded: they are reached through the cloud account, never paired from
 * the TV/plug prompt.
 */
object LanPending {

    fun awaiting(devices: List<LanDevice>): List<LanDevice> = devices
        .filter { it.kind != LanKind.XIAOMI && it.driver != null && !it.paired }
        .sortedWith(compareBy({ kindRank(it.kind) }, { it.name.lowercase(Locale.ROOT) }))

    /** "3 dispositivos para vincular" / "1 dispositivo para vincular". */
    fun label(count: Int): String = when {
        count <= 0 -> ""
        count == 1 -> "1 dispositivo para vincular"
        else -> "$count dispositivos para vincular"
    }

    private fun kindRank(kind: LanKind): Int = when (kind) {
        LanKind.TV -> 0
        LanKind.PLAYER -> 1
        LanKind.SPEAKER -> 2
        LanKind.LIGHT -> 3
        LanKind.SWITCH -> 4
        LanKind.HUB -> 5
        LanKind.ROUTER -> 6
        LanKind.COMPUTER -> 7
        else -> 8
    }
}
