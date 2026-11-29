package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiExtractorParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Parses the extractor's console output. The sample is synthetic: every token
 * and key below is fabricated, never a real account value.
 */
class XiaomiExtractorParserTest {

    private val sample = """
        Devices found for server "us" @ home "123456":
           ---------
           NAME:      Smart Air Purifier 4
           ID:        1234567890
           MAC:       AA:BB:CC:DD:EE:01
           IP:        192.168.1.50
           TOKEN:     00112233445566778899aabbccddee01
           MODEL:     zhimi.airp.mb5
           ---------
           NAME:      Xiaomi Scale S200
           ID:        blt.3.1abcdef
           BLE KEY:   00112233445566778899aabbccddee02
           MAC:       AA:BB:CC:DD:EE:02
           MODEL:     xiaomi.scales.ms113
           ---------
           NAME:      Sensor without key
           ID:        blt.3.1abcdef2
           MAC:       AA:BB:CC:DD:EE:03
           MODEL:     lumi.sensor_ht
           ---------
        Devices found for server "de" @ home "654321":
           ---------
           NAME:      Shared lamp
           ID:        blt.3.1abcdef3
           BLE KEY:   00112233445566778899aabbccddee04
           MAC:       AA:BB:CC:DD:EE:04
           MODEL:     yeelink.light.bslamp2
           ---------
    """.trimIndent()

    @Test
    fun `parses server home and device fields`() {
        val devices = XiaomiExtractorParser.parse(sample)

        assertEquals(4, devices.size)
        val purifier = devices[0]
        assertEquals("Smart Air Purifier 4", purifier.name)
        assertEquals("1234567890", purifier.did)
        assertEquals("zhimi.airp.mb5", purifier.model)
        assertEquals("AA:BB:CC:DD:EE:01", purifier.mac)
        assertEquals("192.168.1.50", purifier.ip)
        assertEquals("00112233445566778899aabbccddee01", purifier.token)
        assertEquals("123456", purifier.home)
        assertEquals("us", purifier.server)
        assertEquals("Wi-Fi", purifier.typeLabel)
        assertTrue(purifier.hasToken)
        assertFalse(purifier.hasKey)
    }

    @Test
    fun `parses ble keys and shared homes`() {
        val devices = XiaomiExtractorParser.parse(sample)
        val byDid = devices.associateBy { it.did }

        val scale = byDid.getValue("blt.3.1abcdef")
        assertEquals("Bluetooth", scale.typeLabel)
        assertEquals("00112233445566778899aabbccddee02", scale.beaconKey)
        assertTrue(scale.hasKey)
        assertEquals("us", scale.server)

        val keyless = byDid.getValue("blt.3.1abcdef2")
        assertFalse(keyless.hasKey)
        assertNull(keyless.beaconKey)
        assertEquals("us", keyless.server)

        val shared = byDid.getValue("blt.3.1abcdef3")
        assertEquals("de", shared.server)
        assertEquals("654321", shared.home)
        assertEquals("00112233445566778899aabbccddee04", shared.beaconKey)
    }

    @Test
    fun `ignores text without device blocks`() {
        assertEquals(emptyList<Any>(), XiaomiExtractorParser.parse("no devices here"))
        assertEquals(emptyList<Any>(), XiaomiExtractorParser.parse(""))
    }

    @Test
    fun `deduplicates repeated device ids`() {
        val repeated = sample + "\n" + sample
        val devices = XiaomiExtractorParser.parse(repeated)
        assertEquals(4, devices.size)
        assertEquals(4, devices.map { it.did }.toSet().size)
    }
}
