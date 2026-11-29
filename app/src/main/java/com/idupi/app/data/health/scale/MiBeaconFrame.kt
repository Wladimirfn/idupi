package com.idupi.app.data.health.scale

/**
 * MiBeacon v2+ service data from a Xiaomi scale (S200, S400/S400 Pro, S800).
 * Frame layout follows the `xiaomi-ble` parser:
 *
 * ```
 * frame control (2 LE) | product id (2 LE) | counter (1) |
 * [MAC (6, reversed) if bit 4] | [capability (1) if bit 5] |
 * [capability IO (1) if capability & 0x20] | payload…
 * ```
 *
 * The frame control bits are:
 * bit 15..12 version, 11..10 auth mode, 9 solicited, 8 registered,
 * 7 mesh, 6 object included, 5 capability included, 4 MAC included,
 * 3 encrypted, 0 request timing.
 *
 * The MAC is never kept whole: the capture shows only its last two bytes and
 * the raw hex blanks the embedded MAC bytes.
 */
object MiBeacon {

    /** 16-bit service UUID advertised by every MiBeacon device. */
    const val SERVICE_UUID = "0000fe95-0000-1000-8000-00805f9b34fb"

    /** Product ids the `xiaomi-ble` device table maps to the S200. */
    val S200_PRODUCT_IDS = setOf(0x45C9, 0x4C04, 0x4DCB)

    /** Encrypted object carrying profile, weight and timestamp. */
    const val OBJECT_WEIGHT = 0x4E16

    /** S400 / S400 Pro body-composition object. */
    const val OBJECT_BODY_COMPOSITION = 0x6E16

    internal const val MIN_LENGTH = 5

    data class Header(
        val offset: Int,
        val mac: ByteArray?,
        val hasMac: Boolean,
        val hasCapability: Boolean,
        val hasObject: Boolean,
        val encrypted: Boolean,
    )

    fun parse(serviceData: ByteArray, address: ByteArray? = null): MiBeaconFrame? {
        if (serviceData.size < MIN_LENGTH) return null
        val frameControl = u16(serviceData, 0)
        val version = frameControl shr 12
        val mesh = (frameControl shr 7) and 1 == 1
        if (mesh || version < 2) return null

        val productId = u16(serviceData, 2)
        val counter = serviceData[4].toInt() and 0xFF
        val header = header(serviceData, address) ?: return null

        var objectId: Int? = null
        if (header.hasObject && !header.encrypted) {
            val start = header.offset
            if (serviceData.size >= start + 3) {
                objectId = u16(serviceData, start)
            }
        }

        val macSuffix = header.mac?.let { mac ->
            "%02X:%02X".format(mac[mac.size - 2].toInt() and 0xFF, mac[mac.size - 1].toInt() and 0xFF)
        }
        val rawHex = if (header.hasMac) {
            serviceData.toRedactedMacHex(5)
        } else {
            serviceData.toHex()
        }

        return MiBeaconFrame(
            productId = productId,
            frameControl = frameControl,
            counter = counter,
            version = version,
            authMode = (frameControl shr 10) and 3,
            mesh = mesh,
            solicited = (frameControl shr 9) and 1 == 1,
            registered = (frameControl shr 8) and 1 == 1,
            requestTiming = frameControl and 1 == 1,
            encrypted = header.encrypted,
            hasMac = header.hasMac,
            hasCapability = header.hasCapability,
            hasObject = header.hasObject,
            macSuffix = macSuffix,
            objectId = objectId,
            rawLength = serviceData.size,
            rawHex = rawHex,
            isS200 = productId in S200_PRODUCT_IDS,
            macBytes = header.mac,
        )
    }

    /**
     * Payload offset and effective MAC, shared with the decryptor so both read
     * the header exactly the same way. Null when the frame is truncated.
     */
    internal fun header(serviceData: ByteArray, address: ByteArray?): Header? {
        if (serviceData.size < MIN_LENGTH) return null
        val frameControl = u16(serviceData, 0)
        if ((frameControl shr 7) and 1 == 1) return null

        var offset = MIN_LENGTH
        val hasMac = (frameControl shr 4) and 1 == 1
        val mac = if (hasMac) {
            if (serviceData.size < offset + 6) return null
            val embedded = serviceData.copyOfRange(offset, offset + 6)
            offset += 6
            embedded.reversedArray()
        } else {
            address?.takeIf { it.size == 6 }?.copyOf()
        }

        val hasCapability = (frameControl shr 5) and 1 == 1
        if (hasCapability) {
            if (serviceData.size <= offset) return null
            val capability = serviceData[offset].toInt() and 0xFF
            offset += 1
            if (capability and 0x20 != 0) {
                if (serviceData.size <= offset) return null
                offset += 1
            }
        }

        val hasObject = (frameControl shr 6) and 1 == 1
        val encrypted = (frameControl shr 3) and 1 == 1
        return Header(
            offset = offset,
            mac = mac,
            hasMac = hasMac,
            hasCapability = hasCapability,
            hasObject = hasObject,
            encrypted = encrypted,
        )
    }

    internal fun u16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    internal fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    /** Raw hex with the six embedded MAC bytes replaced by `??`. */
    internal fun ByteArray.toRedactedMacHex(macStart: Int): String =
        mapIndexed { index, byte ->
            if (index in macStart until macStart + 6) "??" else "%02x".format(byte)
        }.joinToString("")
}

/** One captured advertisement, shaped for the diagnostic sheet. */
data class MiBeaconFrame(
    val productId: Int,
    val frameControl: Int,
    val counter: Int,
    val version: Int,
    val authMode: Int,
    val mesh: Boolean,
    val solicited: Boolean,
    val registered: Boolean,
    val requestTiming: Boolean,
    val encrypted: Boolean,
    val hasMac: Boolean,
    val hasCapability: Boolean,
    val hasObject: Boolean,
    /** Last two bytes of the effective MAC, e.g. `D7:29`; never the whole MAC. */
    val macSuffix: String?,
    /** First object id when the payload is plaintext; null when encrypted/idle. */
    val objectId: Int?,
    val rawLength: Int,
    /** Service data hex with the embedded MAC blanked. */
    val rawHex: String,
    val isS200: Boolean,
    /** Effective MAC bytes for key lookup; never rendered or logged. */
    internal val macBytes: ByteArray? = null,
)
