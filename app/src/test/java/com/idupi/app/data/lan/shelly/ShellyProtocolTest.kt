package com.idupi.app.data.lan.shelly

import com.idupi.app.data.lan.LanDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShellyProtocolTest {

    @Test
    fun `matches shelly mdns service and device names`() {
        val viaMdns = LanDevice(
            id = "lan-1",
            name = "Desk Relay",
            ip = "192.168.1.41",
            services = listOf("._shelly._tcp.local."),
        )
        val viaName = LanDevice(
            id = "lan-2",
            name = "Shelly Plug S",
            ip = "192.168.1.42",
        )
        val unrelated = LanDevice(
            id = "lan-3",
            name = "Living TV",
            ip = "192.168.1.10",
            services = listOf("_androidtvremote2._tcp"),
        )
        assertTrue(ShellyProtocol.matches(viaMdns))
        assertTrue(ShellyProtocol.matches(viaName))
        assertFalse(ShellyProtocol.matches(unrelated))
    }

    @Test
    fun `builds gen2 rpc and gen1 rest urls cleanly`() {
        assertEquals(
            "http://192.168.1.41/rpc/Switch.Set?id=0&on=true",
            ShellyProtocol.gen2SwitchSetUrl("192.168.1.41", on = true),
        )
        assertEquals(
            "http://192.168.1.41:8080/rpc/Light.Set?id=0&on=true&brightness=65",
            ShellyProtocol.gen2LightSetUrl("192.168.1.41", on = true, brightness = 65, port = 8080),
        )
        assertEquals(
            "http://192.168.1.41/relay/0?turn=off",
            ShellyProtocol.gen1RelayUrl("192.168.1.41", on = false),
        )
        assertEquals(
            "http://192.168.1.41/light/0?turn=on&brightness=100",
            ShellyProtocol.gen1LightUrl("192.168.1.41", on = true, brightness = 150),
        )
    }

    @Test
    fun `parses gen2 switch status with power watts and device info`() {
        val statusJson = """
            {
              "switch:0": {
                "id": 0,
                "output": true,
                "apower": 42.6,
                "temperature": { "tC": 37.2 }
              }
            }
        """.trimIndent()
        val infoJson = """{"app":"Plus1PM","gen":2,"model":"SNSW-001P16EU"}"""
        val parsed = ShellyProtocol.parseGen2Status(statusJson, infoJson)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.on)
        assertEquals(42.6, parsed.powerWatts!!, 0.01)
        assertEquals(37.2, parsed.temperatureC!!, 0.01)
        assertEquals("Plus1PM", parsed.model)
        assertEquals(2, parsed.generation)
        assertFalse(parsed.isLight)

        val formatted = ShellyProtocol.formatInfo("Cafetera", parsed)
        assertTrue(formatted.contains("Shelly «Cafetera» (Plus1PM) Gen2"))
        assertTrue(formatted.contains("encendido"))
        assertTrue(formatted.contains("42.6 W"))
    }

    @Test
    fun `parses gen1 light status with brightness and meter`() {
        val gen1Json = """
            {
              "lights": [{ "ison": true, "brightness": 70 }],
              "meters": [{ "power": 8.5 }],
              "temperature": 31.0
            }
        """.trimIndent()
        val parsed = ShellyProtocol.parseGen1Status(gen1Json)
        assertNotNull(parsed)
        assertEquals(true, parsed!!.on)
        assertEquals(70, parsed.brightness)
        assertEquals(8.5, parsed.powerWatts!!, 0.01)
        assertEquals(1, parsed.generation)
        assertTrue(parsed.isLight)
    }

    @Test
    fun `invalid json returns null`() {
        assertNull(ShellyProtocol.parseGen2Status("not json"))
        assertNull(ShellyProtocol.parseGen1Status("{}"))
    }
}
