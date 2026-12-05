package com.idupi.app.data.lan

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What a discovered LAN device most likely is. */
@Serializable
enum class LanKind(val wire: String, val label: String) {
    @SerialName("tv")
    TV("tv", "TV"),

    @SerialName("player")
    PLAYER("player", "Reproductor"),

    @SerialName("speaker")
    SPEAKER("speaker", "Altavoz"),

    @SerialName("light")
    LIGHT("light", "Luz"),

    @SerialName("switch")
    SWITCH("switch", "Interruptor"),

    @SerialName("hub")
    HUB("hub", "Hub domótico"),

    @SerialName("router")
    ROUTER("router", "Router"),

    @SerialName("computer")
    COMPUTER("computer", "Computadora"),

    /** Imported Xiaomi Wi-Fi appliance controlled over miIO (T2). */
    @SerialName("xiaomi")
    XIAOMI("xiaomi", "Xiaomi"),

    @SerialName("other")
    OTHER("other", "Otro"),
    ;

    companion object {
        fun fromWire(value: String?): LanKind? = entries.firstOrNull { it.wire == value }
    }
}

/**
 * One device on the phone's Wi-Fi (lan-devices T1).
 *
 * [id] is a stable hash of the first identity the discovery knows (MAC, UUID or
 * IP), so a device keeps its row across scans and reboots. Evidence fields
 * (`services`, `txt`, `mac`, `uuid`) are what the driver matcher and the
 * restore paths need; the UI only uses name/kind/ip/driver/paired.
 */
@Serializable
data class LanDevice(
    val id: String,
    val name: String,
    val ip: String,
    val kind: LanKind = LanKind.OTHER,
    val manufacturer: String? = null,
    val model: String? = null,
    /**
     * Brand resolved from the MAC OUI (C3), or "MAC privada (teléfono o PC)".
     * Shown when [name] is cryptic, and used by [KindInference]. Null when the
     * OUI is not in the offline table, so it is skipped silently.
     */
    val vendor: String? = null,
    /** Driver id (`lg-webos`), or null when no known driver matches. */
    val driver: String? = null,
    /** True when the driver is written to a public protocol but untested-live. */
    val driverUntested: Boolean = false,
    /** Driver actions the device advertises, as wire names. */
    val capabilities: List<String> = emptyList(),
    val paired: Boolean = false,
    val lastSeenMillis: Long = 0L,
    /** MAC when discovery or the TV provides one; needed for Wake-on-LAN. */
    val mac: String? = null,
    /** Protocol identity from mDNS TXT `id=` when it is not a MAC. */
    val uuid: String? = null,
    /** mDNS service types and SSDP hints seen for this device. */
    val services: List<String> = emptyList(),
    /** mDNS TXT records, decoded as UTF-8 (lowercase keys). */
    val txt: Map<String, String> = emptyMap(),
    /** Ports the discovery learned (mDNS advertised port, UPnP URL port). */
    val ports: List<Int> = emptyList(),
)

/**
 * Protocol evidence for the pure kind/driver inference. One instance is built
 * per candidate after merging mDNS and SSDP data for the same IP.
 */
data class LanEvidence(
    val name: String = "",
    val services: Set<String> = emptySet(),
    val txt: Map<String, String> = emptyMap(),
    val upnpDeviceType: String? = null,
    val manufacturer: String? = null,
    val model: String? = null,
    /** MAC-OUI brand (C3); a recognizable brand also infers the kind. */
    val vendor: String? = null,
    /** Ports discovery already learned, for brand hints like LG's AirPlay. */
    val ports: List<Int> = emptyList(),
)
