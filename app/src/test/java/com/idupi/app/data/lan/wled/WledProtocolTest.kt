package com.idupi.app.data.lan.wled

import com.idupi.app.data.lan.LanDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WledProtocolTest {

    @Test
    fun `matches wled mdns and device name`() {
        val mdns = LanDevice(
            id = "lan-w1",
            name = "Desk Strip",
            ip = "192.168.1.50",
            services = listOf("_wled._tcp"),
        )
        val byName = LanDevice(
            id = "lan-w2",
            name = "WLED Living",
            ip = "192.168.1.51",
        )
        val other = LanDevice(
            id = "lan-w3",
            name = "Chromecast",
            ip = "192.168.1.52",
            services = listOf("_googlecast._tcp"),
        )
        assertTrue(WledProtocol.matches(mdns))
        assertTrue(WledProtocol.matches(byName))
        assertFalse(WledProtocol.matches(other))
    }

    @Test
    fun `maps brightness percentages and builds json payloads`() {
        assertEquals(0, WledProtocol.percentToBrightness(0))
        assertEquals(128, WledProtocol.percentToBrightness(50))
        assertEquals(255, WledProtocol.percentToBrightness(100))
        assertEquals(50, WledProtocol.brightnessToPercent(128))
        assertEquals(100, WledProtocol.brightnessToPercent(255))

        assertEquals("""{"on":true}""", WledProtocol.powerPayload(true))
        assertEquals("""{"on":false,"bri":0}""", WledProtocol.brightnessPayload(0))
        assertEquals("""{"on":true,"bri":128}""", WledProtocol.brightnessPayload(50))
        assertEquals("""{"on":true,"ps":4}""", WledProtocol.presetPayload(4))
    }

    @Test
    fun `parses preset ids cleanly and rejects out of range`() {
        assertEquals(2, WledProtocol.parsePresetId("2"))
        assertEquals(7, WledProtocol.parsePresetId("preset 7"))
        assertEquals(15, WledProtocol.parsePresetId("p15"))
        assertEquals(3, WledProtocol.parsePresetId("#3"))
        assertNull(WledProtocol.parsePresetId("0"))
        assertNull(WledProtocol.parsePresetId("251"))
        assertNull(WledProtocol.parsePresetId("netflix"))
    }

    @Test
    fun `parses wled state and info json`() {
        val state = WledProtocol.parseState("""{"on":true,"bri":204,"ps":3}""")
        val info = WledProtocol.parseInfo("""{"name":"Tira Escritorio","ver":"0.14.4","leds":{"count":120}}""")
        assertNotNull(state)
        assertNotNull(info)
        assertEquals(80, state!!.brightnessPercent)
        assertEquals(3, state.presetId)
        assertEquals("Tira Escritorio", info!!.name)
        assertEquals("0.14.4", info.version)
        assertEquals(120, info.ledCount)

        val summary = WledProtocol.formatInfo("Fallback", info, state)
        assertEquals("WLED «Tira Escritorio» (v0.14.4, 120 LEDs) · encendida al 80%.", summary)
    }
}
