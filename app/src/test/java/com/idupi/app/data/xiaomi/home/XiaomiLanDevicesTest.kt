package com.idupi.app.data.xiaomi.home

import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Imported Xiaomi devices become Hogar rows (T2): only Wi-Fi models, a stable
 * `xiaomi:<did>` id, the miIO driver marker and cloud-only when there is no key.
 */
class XiaomiLanDevicesTest {

    private fun device(
        did: String = "305419896",
        name: String = "Purificador",
        model: String = "zhimi.airp.mb5",
        ip: String = "192.168.1.20",
        token: String = "00112233445566778899aabbccddeeff",
    ) = XiaomiStoredDevice(
        did = did,
        name = name,
        model = model,
        mac = "AA:BB:CC:DD:EE:02",
        ip = ip,
        token = token,
        home = "Casa",
    )

    @Test
    fun `a wifi device becomes a xiaomi home row`() {
        val row = XiaomiLanDevices.from(listOf(device())).single()
        assertEquals("xiaomi:305419896", row.id)
        assertEquals("Purificador", row.name)
        assertEquals("192.168.1.20", row.ip)
        assertEquals(LanKind.XIAOMI, row.kind)
        assertEquals("Xiaomi", row.manufacturer)
        assertEquals("zhimi.airp.mb5", row.model)
        assertEquals(XiaomiLanDevices.DRIVER, row.driver)
        assertTrue(row.paired)
    }

    @Test
    fun `ble devices are not home rows`() {
        val ble = device(did = "blt.3.1abc", model = "xiaomi.scales.ms113", token = "")
        assertTrue(XiaomiLanDevices.from(listOf(ble)).isEmpty())
        assertFalse(XiaomiLanDevices.isWifi(ble))
        assertTrue(XiaomiLanDevices.isWifi(device()))
    }

    @Test
    fun `a zero key is cloud only and not paired`() {
        val zero = device(token = "0".repeat(32))
        assertTrue(XiaomiLanDevices.isCloudOnly(zero))
        assertFalse(XiaomiLanDevices.from(listOf(zero)).single().paired)

        assertTrue(XiaomiLanDevices.isCloudOnly(device(token = "")))
        assertFalse(XiaomiLanDevices.isCloudOnly(device()))
    }

    @Test
    fun `the lan id round trips to its did`() {
        assertEquals("305419896", XiaomiLanIds.didOf(XiaomiLanIds.of("305419896")))
        assertNull(XiaomiLanIds.didOf("lan-tv"))
        assertNull(XiaomiLanIds.didOf("xiaomi:"))
    }
}
