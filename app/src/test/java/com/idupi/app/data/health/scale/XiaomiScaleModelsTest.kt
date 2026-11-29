package com.idupi.app.data.health.scale

import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
