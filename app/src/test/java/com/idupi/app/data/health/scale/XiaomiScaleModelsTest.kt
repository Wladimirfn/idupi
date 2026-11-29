package com.idupi.app.data.health.scale

import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Model auto-detection and key selection by MAC (T3). A PID alone is not
 * identity: the per-MAC key store wins over the default key, and a scale seen
 * without a key is matched against the imported Bluetooth devices by MAC.
 */
class XiaomiScaleModelsTest {

    private val scaleMac = byteArrayOf(0xD0.toByte(), 0x7B, 0x6F, 0x27, 0xD7.toByte(), 0x29)

    @Test
    fun `plain services map to their families`() {
        assertEquals(
            ScaleFamily.MI_SMART_SCALE,
            XiaomiScaleModels.familyForService(XiaomiScaleModels.SERVICE_MI_SCALE),
        )
        assertEquals(
            ScaleFamily.BODY_COMPOSITION,
            XiaomiScaleModels.familyForService(XiaomiScaleModels.SERVICE_BODY_COMPOSITION),
        )
        assertNull(XiaomiScaleModels.familyForService("0000180f-0000-1000-8000-00805f9b34fb"))
    }

    @Test
    fun `product ids map to the documented families`() {
        listOf(0x45C9, 0x4C04, 0x4DCB).forEach { productId ->
            assertEquals(ScaleFamily.S200, XiaomiScaleModels.familyForProduct(productId))
        }
        listOf(0x30D9, 0x3BD5, 0x48CF, 0x4FC2).forEach { productId ->
            assertEquals(ScaleFamily.S400, XiaomiScaleModels.familyForProduct(productId))
        }
        listOf(0x4B05, 0x78BD).forEach { productId ->
            assertEquals(ScaleFamily.S400_PRO, XiaomiScaleModels.familyForProduct(productId))
        }
        assertEquals(ScaleFamily.S800, XiaomiScaleModels.familyForProduct(0x51E2))
        assertNull(XiaomiScaleModels.familyForProduct(0xABCD))
    }

    @Test
    fun `the frame mac becomes canonical hex`() {
        assertEquals("D0:7B:6F:27:D7:29", XiaomiScaleIdentity.macString(scaleMac))
        assertNull(XiaomiScaleIdentity.macString(ByteArray(5)))
        assertNull(XiaomiScaleIdentity.macString(null))
    }

    @Test
    fun `a mac specific key wins over the default key`() {
        val specific = ByteArray(16) { 0x22 }
        val keys = XiaomiBleKeys(
            defaultKey = ByteArray(16) { 0x11 },
            byMac = mapOf(XiaomiBleKeyStore.normalizeMac("d0:7b:6f:27:d7:29")!! to specific),
        )

        assertSame(specific, XiaomiScaleIdentity.keyFor(keys, scaleMac))
        assertEquals(
            0x11,
            requireNotNull(XiaomiScaleIdentity.keyFor(keys, ByteArray(6) { 0x01 }))[0].toInt(),
        )
    }

    @Test
    fun `without a mac key the default key is used`() {
        val keys = XiaomiBleKeys(defaultKey = ByteArray(16) { 0x11 })

        assertEquals(0x11, requireNotNull(XiaomiScaleIdentity.keyFor(keys, scaleMac))[0].toInt())
    }

    @Test
    fun `an imported ble device with the same mac is reported`() {
        val imported = listOf(
            bleDevice(name = "Sensor cocina", mac = "D0:7B:6F:27:D7:29"),
            wifiDevice(name = "Purificador", mac = "D0:7B:6F:27:D7:29"),
        )

        val match = requireNotNull(XiaomiScaleIdentity.importedMatch(imported, scaleMac))

        assertEquals("Sensor cocina", match.name)
    }

    @Test
    fun `a different mac or the wifi import does not match`() {
        val imported = listOf(
            bleDevice(name = "Sensor cocina", mac = "AA:BB:CC:DD:EE:FF"),
            wifiDevice(name = "Purificador", mac = "D0:7B:6F:27:D7:29"),
        )

        assertNull(XiaomiScaleIdentity.importedMatch(imported, scaleMac))
    }

    @Test
    fun `plaintext S200 and S400 measurement objects are rejected`() {
        val s200 = requireNotNull(MiBeacon.parse(plaintextFrame(productId = 0x4C04), null))
        assertEquals(MiBeacon.OBJECT_WEIGHT, s200.objectId)
        assertFalse(s200.encrypted)
        assertFalse(ScaleFramePolicy.accepts(ScaleFamily.S200, s200.encrypted))

        val s400 = requireNotNull(MiBeacon.parse(plaintextFrame(productId = 0x3BD5), null))
        assertEquals(MiBeacon.OBJECT_BODY_COMPOSITION, s400.objectId)
        assertFalse(ScaleFramePolicy.accepts(ScaleFamily.S400, s400.encrypted))
        assertFalse(ScaleFramePolicy.accepts(ScaleFamily.S400_PRO, s400.encrypted))

        assertTrue(ScaleFramePolicy.accepts(ScaleFamily.S200, encrypted = true))
        assertTrue(ScaleFramePolicy.accepts(ScaleFamily.S400, encrypted = true))
        assertTrue(ScaleFramePolicy.accepts(ScaleFamily.S800, encrypted = false))
    }

    @Test
    fun `a wrong per-mac key never falls back to the default key`() {
        val frame = hex(S200_ENCRYPTED)
        val header = requireNotNull(MiBeacon.header(frame, scaleMac))
        val keys = XiaomiBleKeys(
            defaultKey = hex(S200_BINDKEY),
            byMac = mapOf("D0:7B:6F:27:D7:29" to ByteArray(16)),
        )

        assertEquals(
            ScaleDecryptResult.WrongKey,
            XiaomiScaleIdentity.decryptFrame(frame, header, keys, scaleMac),
        )
    }

    @Test
    fun `without a mac key the default key decrypts the frame`() {
        val frame = hex(S200_ENCRYPTED)
        val header = requireNotNull(MiBeacon.header(frame, scaleMac))
        val keys = XiaomiBleKeys(defaultKey = hex(S200_BINDKEY))

        val result = XiaomiScaleIdentity.decryptFrame(frame, header, keys, scaleMac)

        assertTrue(result is ScaleDecryptResult.Payload)
        val reading = requireNotNull(
            MiBeaconCrypto.decodeWeight((result as ScaleDecryptResult.Payload).bytes),
        )
        assertEquals(62.25, reading.weightKg, 0.0001)
    }

    @Test
    fun `a frame without any key is reported missing`() {
        val frame = hex(S200_ENCRYPTED)
        val header = requireNotNull(MiBeacon.header(frame, scaleMac))

        assertEquals(
            ScaleDecryptResult.MissingKey,
            XiaomiScaleIdentity.decryptFrame(frame, header, XiaomiBleKeys(), scaleMac),
        )
    }

    private fun plaintextFrame(productId: Int): ByteArray {
        val objectId = if (
            XiaomiScaleModels.familyForProduct(productId) == ScaleFamily.S200
        ) {
            MiBeacon.OBJECT_WEIGHT
        } else {
            MiBeacon.OBJECT_BODY_COMPOSITION
        }
        val data = when (objectId) {
            MiBeacon.OBJECT_WEIGHT -> hex("164e0901511800008a1b1169")
            else -> hex("166e09" + "00".repeat(9))
        }
        return byteArrayOf(
            0x70,
            0x51, // v5, registered, object, capability, MAC, plaintext
            (productId and 0xFF).toByte(),
            ((productId shr 8) and 0xFF).toByte(),
            0x2A,
            0xFF.toByte(), 0xEE.toByte(), 0xDD.toByte(),
            0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte(),
            0x00,
        ) + data
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    private companion object {
        const val S200_ENCRYPTED = "4859044c019a80a275939010f0abc4fadc0600003d29c044"
        const val S200_BINDKEY = "653b1b10e1cb35e4ac5e60fa45f3bf29"
    }

    private fun bleDevice(name: String, mac: String) = XiaomiStoredDevice(
        did = "blt.12345",
        name = name,
        model = "miaomiaoce.sensor_ht.t2",
        mac = mac,
        ip = "",
        token = "",
        home = "Casa",
    )

    private fun wifiDevice(name: String, mac: String) = XiaomiStoredDevice(
        did = "695123456",
        name = name,
        model = "zhimi.airp.mb5",
        mac = mac,
        ip = "192.168.1.20",
        token = "0".repeat(32),
        home = "Casa",
    )
}
