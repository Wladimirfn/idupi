package com.idupi.app.data.health.scale

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.modes.CCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter

/** Decoded S200 weight object (0x4E16). */
data class WeightReading(
    val profile: Int,
    val weightKg: Double,
    val timestampSeconds: Long,
)

/** One object of a decrypted MiBeacon TLV payload. */
data class MiObject(
    val id: Int,
    val data: ByteArray,
)

/**
 * MiBeacon v4/v5 AES-CCM decoding (polish round T6), following
 * `xiaomi-ble`'s `_decrypt_mibeacon_v4_v5` exactly:
 *
 * - nonce = MAC reversed + product id LE + frame counter + extended counter
 *   (last 7 bytes: 3 extended counter bytes + 4 MIC bytes);
 * - associated data = 0x11;
 * - 4-byte MIC appended to the encrypted payload;
 * - key = the 16-byte bindkey.
 *
 * The captured test vector and the object layout come from xiaomi-ble's
 * `test_Xiaomi_Scale_S200_MJTZC02YM`
 * (https://github.com/Bluetooth-Devices/xiaomi-ble/blob/main/tests/test_parser.py):
 * bindkey 653b1b10e1cb35e4ac5e60fa45f3bf29, address D0:7B:6F:27:D7:29,
 * frame 4859044c019a80a275939010f0abc4fadc0600003d29c044 -> 62.25 kg.
 */
object MiBeaconCrypto {

    private const val MAC_SIZE_BITS = 32
    private val ASSOCIATED_DATA = byteArrayOf(0x11)

    private const val BINDKEY_HEX_LENGTH = 32
    private const val BINDKEY_BYTES = 16

    /** Reads an S200 weight from [serviceData]; null when it cannot be decoded. */
    fun read(
        serviceData: ByteArray,
        address: ByteArray?,
        bindkey: ByteArray?,
    ): WeightReading? {
        val header = MiBeacon.header(serviceData, address) ?: return null
        if (!header.hasObject) return null

        val payload = if (header.encrypted) {
            val key = bindkey?.takeIf { it.size == BINDKEY_BYTES } ?: return null
            decrypt(serviceData, header, key) ?: return null
        } else {
            serviceData.copyOfRange(header.offset, serviceData.size)
        }
        return decodeWeight(payload)
    }

    /**
     * AES-CCM decrypt of one encrypted MiBeacon v4/v5 frame. Null when the
     * frame is truncated or the bindkey is wrong (the tag fails).
     */
    fun decrypt(serviceData: ByteArray, header: MiBeacon.Header, bindkey: ByteArray): ByteArray? {
        if (bindkey.size != BINDKEY_BYTES) return null
        if (serviceData.size < header.offset + 9) return null
        val mac = header.mac ?: return null
        val nonce = mac.reversedArray() +
            serviceData.copyOfRange(2, 5) +
            serviceData.copyOfRange(serviceData.size - 7, serviceData.size - 4)
        val encrypted = serviceData.copyOfRange(header.offset, serviceData.size - 7)
        val mic = serviceData.copyOfRange(serviceData.size - 4, serviceData.size)
        val input = encrypted + mic

        return try {
            val cipher = CCMBlockCipher(AESEngine())
            cipher.init(
                false,
                AEADParameters(
                    KeyParameter(bindkey),
                    MAC_SIZE_BITS,
                    nonce,
                    ASSOCIATED_DATA,
                ),
            )
            val output = ByteArray(cipher.getOutputSize(input.size))
            val processed = cipher.processBytes(input, 0, input.size, output, 0)
            val finalLength = cipher.doFinal(output, processed)
            output.copyOf(processed + finalLength)
        } catch (e: InvalidCipherTextException) {
            null
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /**
     * Walks the TLV payload and returns every complete object. A truncated
     * trailing object is left out; callers that assemble fragments feed the
     * returned object data only.
     */
    fun objects(payload: ByteArray): List<MiObject> {
        val result = mutableListOf<MiObject>()
        var offset = 0
        while (payload.size >= offset + 3) {
            val objectId = MiBeacon.u16(payload, offset)
            val length = payload[offset + 2].toInt() and 0xFF
            val start = offset + 3
            if (payload.size < start + length) break
            result += MiObject(objectId, payload.copyOfRange(start, start + length))
            offset = start + length
        }
        return result
    }

    /** Walks the TLV payload and decodes the first 0x4E16 object. */
    fun decodeWeight(payload: ByteArray): WeightReading? {
        val data = objects(payload)
            .firstOrNull { it.id == MiBeacon.OBJECT_WEIGHT && it.data.size == 9 }
            ?.data ?: return null
        val profile = data[0].toInt() and 0xFF
        val rawWeight = u32(data, 1)
        if (rawWeight <= 0L) return null
        return WeightReading(
            profile = profile,
            weightKg = rawWeight / 100.0,
            timestampSeconds = u32(data, 5),
        )
    }

    /** Stable Health Connect id for one S200 measurement. */
    fun clientRecordId(counter: Int, timestampSeconds: Long): String =
        "idupi-s200-$counter-$timestampSeconds"

    /**
     * Accepts the 32 hexadecimal characters of a bindkey, tolerating the
     * separators the Xiaomi tools print (spaces, colons, hyphens).
     */
    fun parseBindkey(raw: String): ByteArray? {
        val clean = raw.trim()
            .replace(" ", "")
            .replace(":", "")
            .replace("-", "")
        if (clean.length != BINDKEY_HEX_LENGTH) return null
        if (clean.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' }) return null
        return ByteArray(BINDKEY_BYTES) { index ->
            clean.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }
    }

    private fun u32(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFF) or
            ((bytes[offset + 1].toLong() and 0xFF) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFF) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFF) shl 24)
}
