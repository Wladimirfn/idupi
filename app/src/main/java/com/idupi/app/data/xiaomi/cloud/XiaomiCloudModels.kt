package com.idupi.app.data.xiaomi.cloud

import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice

/** Xiaomi regions the extractor scans, in its order. */
enum class XiaomiCloudRegion(val code: String, val baseUrl: String) {
    CN("cn", "https://api.io.mi.com/app"),
    DE("de", "https://de.api.io.mi.com/app"),
    US("us", "https://us.api.io.mi.com/app"),
    RU("ru", "https://ru.api.io.mi.com/app"),
    TW("tw", "https://tw.api.io.mi.com/app"),
    SG("sg", "https://sg.api.io.mi.com/app"),
    IN("in", "https://in.api.io.mi.com/app"),
    I2("i2", "https://i2.api.io.mi.com/app"),
    ;

    companion object {
        fun fromCode(code: String): XiaomiCloudRegion? = entries.firstOrNull { it.code == code }
    }
}

/**
 * A logged-in Xiaomi account. It lives in memory only, is never serialized and
 * is dropped once the device list has been read.
 */
data class XiaomiSession(
    val userId: String,
    val ssecurity: String,
    val serviceToken: String,
) {
    /** Never print the credentials if an instance reaches a log or crash report. */
    override fun toString(): String = "XiaomiSession(userId=$userId)"
}

data class XiaomiHome(
    val id: String,
    val owner: String,
    val name: String?,
)

/**
 * One Xiaomi device as found in the cloud or in the extractor's text. Wi-Fi
 * devices carry a token; Bluetooth devices may carry a beacon key.
 */
data class XiaomiDeviceCandidate(
    val did: String,
    val name: String,
    val model: String,
    val mac: String,
    val ip: String,
    val token: String,
    val beaconKey: String?,
    val home: String,
    val server: String?,
) {
    val isBluetooth: Boolean get() = did.startsWith("blt.")
    val typeLabel: String get() = if (isBluetooth) "Bluetooth" else "Wi-Fi"
    val hasKey: Boolean get() = !beaconKey.isNullOrBlank()
    val hasToken: Boolean get() = token.isNotBlank()

    /** Token and BLE key are credentials: never print them. */
    override fun toString(): String =
        "XiaomiDeviceCandidate(did=$did, name=$name, model=$model, " +
            "hasToken=$hasToken, hasKey=$hasKey)"

    fun toStored(): XiaomiStoredDevice = XiaomiStoredDevice(
        did = did,
        name = name,
        model = model,
        mac = mac,
        ip = ip,
        token = token,
        home = home,
        room = null,
    )

    companion object {
        fun fromCloud(
            did: String,
            name: String,
            model: String,
            mac: String,
            ip: String,
            token: String,
            beaconKey: String?,
            home: XiaomiHome,
            region: XiaomiCloudRegion,
        ): XiaomiDeviceCandidate = XiaomiDeviceCandidate(
            did = did,
            name = name,
            model = model,
            mac = mac,
            ip = ip,
            token = token,
            beaconKey = beaconKey,
            home = home.name ?: home.id,
            server = region.code,
        )
    }
}

data class XiaomiScanProgress(
    val region: XiaomiCloudRegion,
    val index: Int,
    val total: Int,
    val devicesFound: Int,
)

data class XiaomiScanResult(
    val devices: List<XiaomiDeviceCandidate>,
    val failedRegions: Int,
)

/** A cloud call that Xiaomi answered with an error; never carries a raw body. */
class XiaomiCloudException(message: String) : Exception(message)
