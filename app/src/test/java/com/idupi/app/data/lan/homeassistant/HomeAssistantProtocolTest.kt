package com.idupi.app.data.lan.homeassistant

import com.idupi.app.data.lan.LanDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeAssistantProtocolTest {

    private val sampleStates = HomeAssistantProtocol.parseStates(
        """
        [
          {"entity_id": "light.living", "state": "off", "attributes": {"friendly_name": "Luz Living"}},
          {"entity_id": "light.escritorio", "state": "on", "attributes": {"friendly_name": "Luz Escritorio"}},
          {"entity_id": "switch.cafetera", "state": "off", "attributes": {"friendly_name": "Cafetera"}},
          {"entity_id": "scene.cine", "state": "scening", "attributes": {"friendly_name": "Modo Cine"}},
          {"entity_id": "cover.persiana_living", "state": "closed", "attributes": {"friendly_name": "Persiana Living"}},
          {"entity_id": "lock.puerta_principal", "state": "locked", "attributes": {"friendly_name": "Puerta Principal"}}
        ]
        """.trimIndent()
    )

    @Test
    fun `matches home assistant mdns and resolves port`() {
        val viaMdns = LanDevice(
            id = "lan-ha",
            name = "Home",
            ip = "192.168.1.90",
            services = listOf("_home-assistant._tcp"),
            ports = listOf(8123),
        )
        val viaTxt = LanDevice(
            id = "lan-ha2",
            name = "Home Assistant",
            ip = "192.168.1.91",
            txt = mapOf("internal_url" to "http://192.168.1.91:8124"),
        )
        assertTrue(HomeAssistantProtocol.matches(viaMdns))
        assertEquals(8123, HomeAssistantProtocol.portOf(viaMdns))
        assertTrue(HomeAssistantProtocol.matches(viaTxt))
        assertEquals(8124, HomeAssistantProtocol.portOf(viaTxt))
    }

    @Test
    fun `sanitizes bearer tokens and blocks header injection`() {
        val valid = "eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0In0.sig123456"
        assertEquals(valid, HomeAssistantProtocol.sanitizeToken("Bearer $valid"))
        assertNull(HomeAssistantProtocol.sanitizeToken("short"))
        assertNull(HomeAssistantProtocol.sanitizeToken("$valid\r\nX-Evil: 1"))
    }

    @Test
    fun `service url rejects path traversal or invalid identifiers`() {
        assertEquals(
            "http://192.168.1.90:8123/api/services/light/turn_on",
            HomeAssistantProtocol.serviceUrl("192.168.1.90", "light", "turn_on"),
        )
        assertNull(HomeAssistantProtocol.serviceUrl("192.168.1.90", "../config", "turn_on"))
        assertNull(HomeAssistantProtocol.serviceUrl("192.168.1.90", "light", "turn_on?foo=bar"))
    }

    @Test
    fun `plans spanish intent commands and scenes accurately`() {
        val turnOn = HomeAssistantProtocol.planCommand("encender luz living", sampleStates)
        assertTrue(turnOn is HaCommandPlan.ServiceCall)
        turnOn as HaCommandPlan.ServiceCall
        assertEquals("light", turnOn.domain)
        assertEquals("turn_on", turnOn.service)
        assertEquals("light.living", turnOn.entityId)

        val turnOff = HomeAssistantProtocol.planCommand("apagar cafetera", sampleStates)
        assertTrue(turnOff is HaCommandPlan.ServiceCall)
        turnOff as HaCommandPlan.ServiceCall
        assertEquals("switch", turnOff.domain)
        assertEquals("turn_off", turnOff.service)
        assertEquals("switch.cafetera", turnOff.entityId)

        val scene = HomeAssistantProtocol.planCommand("modo cine", sampleStates)
        assertTrue(scene is HaCommandPlan.ServiceCall)
        scene as HaCommandPlan.ServiceCall
        assertEquals("scene", scene.domain)
        assertEquals("turn_on", scene.service)
        assertEquals("scene.cine", scene.entityId)

        val cover = HomeAssistantProtocol.planCommand("abrir persiana living", sampleStates)
        assertTrue(cover is HaCommandPlan.ServiceCall)
        cover as HaCommandPlan.ServiceCall
        assertEquals("cover", cover.domain)
        assertEquals("open_cover", cover.service)
    }

    @Test
    fun `blocks locks from fuzzy voice matching while allowing explicit service calls`() {
        val fuzzyLock = HomeAssistantProtocol.planCommand("abrir puerta principal", sampleStates)
        assertEquals(HaCommandPlan.NotFound, fuzzyLock)

        val directLock = HomeAssistantProtocol.planCommand("lock.puerta_principal", sampleStates)
        assertTrue(directLock is HaCommandPlan.Invalid)

        val explicitLock = HomeAssistantProtocol.planCommand(
            "lock.unlock lock.puerta_principal",
            sampleStates,
        )
        assertTrue(explicitLock is HaCommandPlan.ServiceCall)
        explicitLock as HaCommandPlan.ServiceCall
        assertEquals("lock", explicitLock.domain)
        assertEquals("unlock", explicitLock.service)
        assertEquals("lock.puerta_principal", explicitLock.entityId)
    }

    @Test
    fun `reports ambiguity when two lights share the same keyword`() {
        val ambiguous = HomeAssistantProtocol.planCommand("apagar luz", sampleStates)
        assertTrue(ambiguous is HaCommandPlan.Ambiguous)
        ambiguous as HaCommandPlan.Ambiguous
        assertEquals(2, ambiguous.candidates.size)
    }

    @Test
    fun `formats config and controllable inventory summary`() {
        val config = HomeAssistantProtocol.parseConfig(
            """{"location_name":"Casa","version":"2026.11.0"}"""
        )
        assertNotNull(config)
        val summary = HomeAssistantProtocol.formatSummary("HA", config, sampleStates)
        assertTrue(summary.contains("Home Assistant «Casa» (v2026.11.0)"))
        assertTrue(summary.contains("2 luces"))
        assertTrue(summary.contains("1 interruptores"))
        assertTrue(summary.contains("1 escenas"))
        assertFalse(summary.contains("Puerta Principal"))
    }
}
