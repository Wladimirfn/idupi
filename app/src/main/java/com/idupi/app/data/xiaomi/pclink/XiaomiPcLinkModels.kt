package com.idupi.app.data.xiaomi.pclink

import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import kotlinx.serialization.Serializable

/**
 * Wire models for the PC-assisted Xiaomi link (T9).
 *
 * The PC runs the extractor's QR flow natively: it starts the session, the
 * phone opens [XiaomiPcLinkStart.loginUrl] so the owner finishes the sign-in in
 * a browser (Google works there, and Xiaomi Home can handle it when installed),
 * and the PC scans the eight regions. The phone only claims the prepared device
 * list once and imports it into the encrypted stores.
 *
 * These objects carry tokens and keys; their `toString` never prints them.
 */
@Serializable
data class XiaomiPcLinkStart(
    val linkId: String = "",
    val loginUrl: String = "",
    val expiresAt: String? = null,
) {
    /** The login URL's query string carries the long-poll token. */
    override fun toString(): String =
        "XiaomiPcLinkStart(linkId=$linkId, expiresAt=$expiresAt)"
}

/** One progress read of an active link, as the PC reports it. */
@Serializable
data class XiaomiPcLinkStatus(
    val linkId: String = "",
    val state: String = "",
    val regionsDone: Int = 0,
    val regionsTotal: Int = 0,
    val deviceCount: Int = 0,
    val error: String? = null,
)

/** The one-shot claim payload; the server wipes it after this call. */
@Serializable
data class XiaomiPcLinkClaim(
    val devices: List<XiaomiPcLinkClaimDevice> = emptyList(),
) {
    override fun toString(): String = "XiaomiPcLinkClaim(devices=${devices.size})"
}

/**
 * One device the PC found. Field names follow the contract exactly
 * (`beaconkey`, `region`); nothing here is persisted before the import.
 */
@Serializable
data class XiaomiPcLinkClaimDevice(
    val did: String = "",
    val name: String = "",
    val model: String = "",
    val mac: String = "",
    val ip: String = "",
    val token: String = "",
    val beaconkey: String? = null,
    val home: String = "",
    val region: String? = null,
) {

    fun toCandidate(): XiaomiDeviceCandidate = XiaomiDeviceCandidate(
        did = did,
        name = name,
        model = model,
        mac = mac,
        ip = ip,
        token = token,
        beaconKey = beaconkey?.takeIf { it.isNotBlank() },
        home = home,
        server = region?.takeIf { it.isNotBlank() },
    )

    /** A device's token and BLE key never belong in a log or crash report. */
    override fun toString(): String = "XiaomiPcLinkClaimDevice(did=$did)"
}
