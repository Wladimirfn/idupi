package com.idupi.app.data.health.scale

import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice

/** Xiaomi scale families T3 recognizes, with the name the card shows. */
enum class ScaleFamily(val displayName: String) {
    MI_SMART_SCALE("Mi Smart Scale"),
    BODY_COMPOSITION("Body Composition"),
    S200("S200"),
    S400("S400"),
    S400_PRO("S400 Pro"),
    S800("S800"),
    UNKNOWN("Xiaomi"),
}

/** The unit flag of a plaintext scale frame. */
enum class ScaleUnit { KG, LB, JIN }

/**
 * One plaintext measurement from 0x181D or 0x181B.
 *
 * [weightKg] is null when the frame's unit cannot be converted honestly (jin):
 * the research says the jin conversion differs between implementations, so the
 * card reports the unit instead of guessing a number.
 */
data class PlainScaleReading(
    val family: ScaleFamily,
    val unit: ScaleUnit,
    val rawWeight: Int,
    val weightKg: Double?,
    val stabilized: Boolean,
    val removed: Boolean,
    val impedanceOhms: Double? = null,
    val note: String? = null,
) {
    /** Only a stable, present reading in a known unit may be saved. */
    val isSaveable: Boolean
        get() = weightKg != null && stabilized && !removed
}

/**
 * Clean-room parsers for the two plaintext scale services (T3). Layouts follow
 * the research matrix; no code from GPL implementations was used.
 *
 * - Mi Smart Scale, 0x181D, 10 B: byte 0 flags (bit 0 lb, bit 4 jin, bit 5
 *   stabilized, bit 7 removed); weight u16 LE bytes 1-2; kg = raw / 200, and
 *   in lb mode raw / 100 lb.
 * - Body Composition, 0x181B, 13 B: byte 0 bit 0 lb; byte 1 bit 1 impedance,
 *   bit 5 stabilized, bit 6 jin, bit 7 removed; impedance u16 LE bytes 9-10
 *   (0.1 ohm); weight u16 LE bytes 11-12; kg = raw / 200, lb = raw / 100 lb.
 */
object PlainScaleParser {

    private const val POUNDS_TO_KG = 0.45359237
    private const val JIN_NOTE = "unidad jin no soportada"

    fun parse(serviceUuid: String, data: ByteArray): PlainScaleReading? =
        when (serviceUuid.lowercase()) {
            XiaomiScaleModels.SERVICE_MI_SCALE -> parseMiScale(data)
            XiaomiScaleModels.SERVICE_BODY_COMPOSITION -> parseBodyComposition(data)
            else -> null
        }

    private fun parseMiScale(data: ByteArray): PlainScaleReading? {
        if (data.size < 3) return null
        val flags = data[0].toInt() and 0xFF
        return reading(
            family = ScaleFamily.MI_SMART_SCALE,
            pound = flags and 0x01 != 0,
            jin = flags and 0x10 != 0,
            stabilized = flags and 0x20 != 0,
            removed = flags and 0x80 != 0,
            rawWeight = MiBeacon.u16(data, 1),
            impedanceRaw = null,
        )
    }

    private fun parseBodyComposition(data: ByteArray): PlainScaleReading? {
        if (data.size < 13) return null
        val flags0 = data[0].toInt() and 0xFF
        val flags1 = data[1].toInt() and 0xFF
        return reading(
            family = ScaleFamily.BODY_COMPOSITION,
            pound = flags0 and 0x01 != 0,
            jin = flags1 and 0x40 != 0,
            stabilized = flags1 and 0x20 != 0,
            removed = flags1 and 0x80 != 0,
            rawWeight = MiBeacon.u16(data, 11),
            impedanceRaw = if (flags1 and 0x02 != 0) MiBeacon.u16(data, 9) else null,
        )
    }

    private fun reading(
        family: ScaleFamily,
        pound: Boolean,
        jin: Boolean,
        stabilized: Boolean,
        removed: Boolean,
        rawWeight: Int,
        impedanceRaw: Int?,
    ): PlainScaleReading {
        val unit = when {
            jin -> ScaleUnit.JIN
            pound -> ScaleUnit.LB
            else -> ScaleUnit.KG
        }
        val weightKg = when {
            jin -> null
            pound -> rawWeight / 100.0 * POUNDS_TO_KG
            else -> rawWeight / 200.0
        }
        val note = when {
            jin -> JIN_NOTE
            removed -> "La pesa quitó la lectura."
            else -> null
        }
        return PlainScaleReading(
            family = family,
            unit = unit,
            rawWeight = rawWeight,
            weightKg = weightKg,
            stabilized = stabilized,
            removed = removed,
            // Body Composition Service impedance resolution is 0.1 ohm.
            impedanceOhms = impedanceRaw?.let { it / 10.0 },
            note = note,
        )
    }
}

/** One complete 0x6E16 object from an S400 / S400 Pro. */
data class S400Reading(
    val profile: Int,
    val timestampSeconds: Long,
    val weightKg: Double?,
    val heartRateBpm: Int?,
    val impedanceOhms: Double?,
) {
    val hasWeight: Boolean get() = weightKg != null
}

/**
 * S400 / S400 Pro body-composition object (T3), clean-room from the documented
 * layout: profile u8, packed u32, timestamp u32. The packed word holds weight
 * in 0.1 kg (bits 0-10; 0x7FF or 0 = no weight), heart rate minus 50 in bits
 * 11-17 (7 bits, decoded back with +50) and impedance in 0.1 ohm in bits
 * 18-31.
 *
 * Field order matters: xiaomi-ble reads the object with `struct.unpack("<BII",
 * ...)` (profile, packed, timestamp) and the ESPHome S400 documentation lists
 * data[1-4] as the packed metrics and data[5-8] as the timestamp. The research
 * matrix in this repository had the last two fields swapped; the vector tests
 * pin the verified order.
 */
object S400Scale {

    const val OBJECT_ID = MiBeacon.OBJECT_BODY_COMPOSITION
    const val OBJECT_LENGTH = 9

    private const val NO_WEIGHT = 0x7FF
    private const val HEART_RATE_OFFSET = 50

    fun decode(data: ByteArray): S400Reading? {
        if (data.size < OBJECT_LENGTH) return null
        val packed = u32(data, 1)
        val weightTenths = (packed and 0x7FF).toInt()
        val heartRateField = ((packed shr 11) and 0x7F).toInt()
        val impedanceTenths = ((packed shr 18) and 0x3FFF).toInt()
        return S400Reading(
            profile = data[0].toInt() and 0xFF,
            timestampSeconds = u32(data, 5),
            weightKg = weightTenths
                .takeIf { it != 0 && it != NO_WEIGHT }
                ?.let { it / 10.0 },
            heartRateBpm = heartRateField
                .takeIf { it in 1..126 }
                ?.plus(HEART_RATE_OFFSET),
            impedanceOhms = impedanceTenths.takeIf { it > 0 }?.let { it / 10.0 },
        )
    }

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
}

/**
 * Bounded per-device assembly of an S400 weigh-in (T3).
 *
 * The documented protocol sends the object 0x6E16 twice in the same weigh-in,
 * with different frame counters: first the weight with heart rate and the
 * 50 kHz impedance, then a final packet with no weight whose impedance is the
 * 250 kHz one. That final packet is the "stable" marker, so a weight packet
 * that carries impedance waits up to [timeoutMillis] for it; a weight-only
 * packet (socks, or no impedance) is final on its own. If the final packet is
 * lost, [flush] delivers the buffered weight after the window.
 *
 * A packet whose 0x6E16 data is fragmented is buffered and appended before it
 * reaches the same session, which covers a receiver that drops part of a
 * payload.
 */
class ScalePacketAssembler(
    private val timeoutMillis: Long = DEFAULT_TIMEOUT_MS,
) {

    private data class Fragment(
        val data: ByteArray,
        val lastSeenMillis: Long,
    )

    private data class Session(
        var weight: S400Reading? = null,
        var final: S400Reading? = null,
        var lastSeenMillis: Long = 0,
    )

    private val fragments = mutableMapOf<String, Fragment>()
    private val sessions = mutableMapOf<String, Session>()

    /** Feeds one decrypted payload; returns a confirmed reading when complete. */
    fun feed(deviceKey: String, payload: ByteArray, nowMillis: Long): S400Reading? {
        val data = objectData(deviceKey, payload, nowMillis) ?: return null
        val reading = S400Scale.decode(data) ?: return null
        return feedReading(deviceKey, reading, nowMillis)
    }

    /** Feeds one already-decoded object. */
    fun feedReading(deviceKey: String, reading: S400Reading, nowMillis: Long): S400Reading? {
        val session = sessions.getOrPut(deviceKey) { Session() }
        if (nowMillis - session.lastSeenMillis > timeoutMillis) {
            session.weight = null
            session.final = null
        }
        session.lastSeenMillis = nowMillis

        if (reading.hasWeight) {
            session.weight = reading
            if (reading.impedanceOhms == null) {
                // Socks or a weight-only advert: this is the final packet.
                sessions.remove(deviceKey)
                return reading
            }
            val final = session.final
            if (final != null) {
                sessions.remove(deviceKey)
                return combine(reading, final)
            }
            return null
        }

        if (reading.impedanceOhms == null) {
            // "Stepped off" reset packet.
            sessions.remove(deviceKey)
            return null
        }
        session.final = reading
        val weight = session.weight ?: return null
        sessions.remove(deviceKey)
        return combine(weight, reading)
    }

    /**
     * Delivers a weight packet whose final packet did not arrive inside the
     * window. Null while the window is still open or when nothing is pending.
     */
    fun flush(deviceKey: String, nowMillis: Long): S400Reading? {
        val session = sessions[deviceKey] ?: return null
        if (nowMillis - session.lastSeenMillis <= timeoutMillis) return null
        sessions.remove(deviceKey)
        return session.weight
    }

    /** Takes the buffered weight when the scan ends, window or not. */
    fun takePending(deviceKey: String): S400Reading? =
        sessions.remove(deviceKey)?.weight

    fun hasPending(deviceKey: String): Boolean =
        sessions[deviceKey]?.weight != null

    fun expire(nowMillis: Long) {
        fragments.entries.removeAll { nowMillis - it.value.lastSeenMillis > timeoutMillis }
        sessions.entries.removeAll { nowMillis - it.value.lastSeenMillis > timeoutMillis }
    }

    fun reset() {
        fragments.clear()
        sessions.clear()
    }

    fun pendingCount(): Int = sessions.size

    private fun objectData(deviceKey: String, payload: ByteArray, nowMillis: Long): ByteArray? {
        val objects = MiBeaconCrypto.objects(payload)
        val complete = objects.firstOrNull {
            it.id == S400Scale.OBJECT_ID && it.data.size >= S400Scale.OBJECT_LENGTH
        }?.data
        if (complete != null) {
            fragments.remove(deviceKey)
            return complete
        }
        if (objects.any { it.id != S400Scale.OBJECT_ID }) return null
        val fragment = objects.firstOrNull { it.id == S400Scale.OBJECT_ID }?.data
            ?: return null
        if (fragment.isEmpty()) return null

        val previous = fragments[deviceKey]
        val buffered = if (
            previous != null && nowMillis - previous.lastSeenMillis <= timeoutMillis
        ) {
            previous.data + fragment
        } else {
            fragment
        }
        if (buffered.size >= S400Scale.OBJECT_LENGTH) {
            fragments.remove(deviceKey)
            return buffered.copyOf(S400Scale.OBJECT_LENGTH)
        }
        fragments[deviceKey] = Fragment(buffered, nowMillis)
        return null
    }

    /**
     * The weight packet's 50 kHz impedance is the one paired with the reading;
     * the final packet only confirms it unless the weight packet had none.
     */
    private fun combine(weight: S400Reading, final: S400Reading): S400Reading =
        weight.copy(impedanceOhms = weight.impedanceOhms ?: final.impedanceOhms)

    companion object {
        const val DEFAULT_TIMEOUT_MS = 3_000L
    }
}

/** Family tables shared by the scanner, the card and the tests. */
object XiaomiScaleModels {

    const val SERVICE_MI_SCALE = "0000181d-0000-1000-8000-00805f9b34fb"
    const val SERVICE_BODY_COMPOSITION = "0000181b-0000-1000-8000-00805f9b34fb"

    /** S800 ms116; its 0x4E16 object has another interpretation (research §5). */
    const val PRODUCT_S800 = 0x51E2

    private val S400_PRODUCT_IDS = setOf(0x30D9, 0x3BD5, 0x48CF, 0x4FC2)
    private val S400_PRO_PRODUCT_IDS = setOf(0x4B05, 0x78BD)

    fun familyForService(uuid: String): ScaleFamily? = when (uuid.lowercase()) {
        SERVICE_MI_SCALE -> ScaleFamily.MI_SMART_SCALE
        SERVICE_BODY_COMPOSITION -> ScaleFamily.BODY_COMPOSITION
        else -> null
    }

    fun familyForProduct(productId: Int): ScaleFamily? = when (productId) {
        in MiBeacon.S200_PRODUCT_IDS -> ScaleFamily.S200
        in S400_PRODUCT_IDS -> ScaleFamily.S400
        in S400_PRO_PRODUCT_IDS -> ScaleFamily.S400_PRO
        PRODUCT_S800 -> ScaleFamily.S800
        else -> null
    }
}

/**
 * Encryption policy for the MiBeacon measurement objects (XH-04).
 *
 * The S200 weight object (0x4E16) and the S400/S400 Pro body-composition object
 * (0x6E16) only exist inside AES-CCM frames. A plaintext object with those ids
 * is an injected reading, so those families are rejected unless the frame is
 * encrypted. The plaintext services (0x181D/0x181B) are unaffected.
 */
object ScaleFramePolicy {

    fun requiresEncryption(family: ScaleFamily): Boolean = when (family) {
        ScaleFamily.S200, ScaleFamily.S400, ScaleFamily.S400_PRO -> true
        else -> false
    }

    fun accepts(family: ScaleFamily, encrypted: Boolean): Boolean =
        encrypted || !requiresEncryption(family)
}

/** Outcome of decrypting one MiBeacon frame with the stored keys (XH-04). */
sealed interface ScaleDecryptResult {
    data object NotEncrypted : ScaleDecryptResult
    data object MissingKey : ScaleDecryptResult

    /** The selected key failed the CCM tag; the default key is NOT retried. */
    data object WrongKey : ScaleDecryptResult

    class Payload(val bytes: ByteArray) : ScaleDecryptResult
}

/**
 * Identity helpers for D4: the key is picked by the frame MAC when it has one,
 * and a scale seen without a key is matched against the imported Bluetooth
 * devices by MAC. MACs are handled in memory only; nothing here logs them.
 */
object XiaomiScaleIdentity {

    fun macString(mac: ByteArray?): String? =
        mac?.takeIf { it.size == 6 }
            ?.joinToString(":") { "%02X".format(it.toInt() and 0xFF) }

    fun keyFor(keys: XiaomiBleKeys, mac: ByteArray?): ByteArray? =
        keys.keyFor(macString(mac))

    /**
     * Decrypts [serviceData] with exactly one key. When the MAC has its own
     * key, a failed CCM tag is final: falling back to the default key would
     * accept a reading authenticated for another device.
     */
    fun decryptFrame(
        serviceData: ByteArray,
        header: MiBeacon.Header,
        keys: XiaomiBleKeys,
        mac: ByteArray?,
    ): ScaleDecryptResult {
        if (!header.encrypted) return ScaleDecryptResult.NotEncrypted
        val key = keyFor(keys, mac) ?: return ScaleDecryptResult.MissingKey
        val payload = MiBeaconCrypto.decrypt(serviceData, header, key)
            ?: return ScaleDecryptResult.WrongKey
        return ScaleDecryptResult.Payload(payload)
    }

    fun importedMatch(
        devices: List<XiaomiStoredDevice>,
        mac: ByteArray?,
    ): XiaomiStoredDevice? {
        val normalized = XiaomiBleKeyStore.normalizeMac(macString(mac)) ?: return null
        return devices.firstOrNull { device ->
            device.did.startsWith("blt.") &&
                XiaomiBleKeyStore.normalizeMac(device.mac) == normalized
        }
    }

    /** In-memory map key; never rendered or logged. */
    fun deviceKey(productId: Int, mac: ByteArray?, addressHex: String?): String =
        macString(mac)
            ?: XiaomiBleKeyStore.normalizeMac(addressHex)
            ?: "product-$productId"
}
