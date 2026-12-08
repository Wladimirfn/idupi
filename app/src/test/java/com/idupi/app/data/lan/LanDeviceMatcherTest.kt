package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Room/kind/nickname resolution for the `devices` command (home-control T2):
 * "la tele del cuarto", "la LG", "el televisor del living", nicknames and the
 * ambiguity that must never send a command.
 */
class LanDeviceMatcherTest {

    private val lg = HomeDevice(
        device = LanDevice(
            id = "lan-lg",
            name = "LG webOS TV",
            ip = "192.168.1.11",
            kind = LanKind.TV,
        ),
        room = "Cuarto",
        nickname = "La tele grande",
    )
    private val samsung = HomeDevice(
        device = LanDevice(
            id = "lan-sam",
            name = "Samsung TV",
            ip = "192.168.1.12",
            kind = LanKind.TV,
        ),
        room = "Living",
    )
    private val dormi = HomeDevice(
        device = LanDevice(
            id = "lan-dormi",
            name = "TV del dormitorio",
            ip = "192.168.1.13",
            kind = LanKind.TV,
        ),
        room = "Dormitorio",
    )
    private val sonos = HomeDevice(
        device = LanDevice(
            id = "lan-sonos",
            name = "Sonos One",
            ip = "192.168.1.20",
            kind = LanKind.SPEAKER,
        ),
        room = "Living",
        nickname = "Parlante del living",
    )
    private val devices = listOf(lg, samsung, dormi, sonos)

    private fun resolve(query: String, defaults: Map<String, String> = emptyMap()) =
        LanDeviceMatcher.resolve(query, devices) { kind, room ->
            defaults[LanHome.defaultKey(kind, room)]
        }

    @Test
    fun `room and kind resolve the device`() {
        assertEquals("lan-lg", resolve("la tele del cuarto").home?.device?.id)
        assertEquals("lan-sam", resolve("televisor del living").home?.device?.id)
        assertEquals("lan-dormi", resolve("tele del dormitorio").home?.device?.id)
        assertEquals("lan-sonos", resolve("el parlante del living").home?.device?.id)
        assertEquals("lan-lg", resolve("la TV del cuarto").home?.device?.id)
    }

    @Test
    fun `brand name resolves without a room`() {
        assertEquals("lan-lg", resolve("la LG").home?.device?.id)
        assertEquals("lan-lg", resolve("lg").home?.device?.id)
        assertEquals("lan-sonos", resolve("sonos").home?.device?.id)
    }

    @Test
    fun `nickname exact and fuzzy resolve`() {
        assertEquals("lan-lg", resolve("la tele grande").home?.device?.id)
        assertEquals("lan-lg", resolve("tele grandi").home?.device?.id)
        assertEquals("lan-sonos", resolve("parlante del living").home?.device?.id)
    }

    @Test
    fun `a room with no such kind does not fall back elsewhere`() {
        assertNull(resolve("la tele de la cocina").home)
    }

    @Test
    fun `two devices of the kind and room are ambiguous without a default`() {
        val second = HomeDevice(
            device = LanDevice(
                id = "lan-second",
                name = "Otra TV",
                ip = "192.168.1.40",
                kind = LanKind.TV,
            ),
            room = "Cuarto",
        )
        val match = LanDeviceMatcher.resolve("la tele del cuarto", devices + second)
        assertNull(match.home)
        assertTrue(match.ambiguous)
        assertEquals(2, match.candidates.size)
    }

    @Test
    fun `the default device per kind and room breaks the tie`() {
        val second = HomeDevice(
            device = LanDevice(
                id = "lan-second",
                name = "Otra TV",
                ip = "192.168.1.40",
                kind = LanKind.TV,
            ),
            room = "Cuarto",
        )
        val match = LanDeviceMatcher.resolve(
            "la tele del cuarto",
            devices + second,
        ) { kind, room ->
            if (kind == LanKind.TV && room == "Cuarto") "lan-second" else null
        }
        assertEquals("lan-second", match.home?.device?.id)
    }

    @Test
    fun `two tvs without a room are ambiguous`() {
        val match = resolve("la tele")
        assertNull(match.home)
        assertTrue(match.ambiguous)
    }

    @Test
    fun `exact id and ip still win`() {
        assertEquals("lan-lg", resolve("lan-lg").home?.device?.id)
        assertEquals("lan-sonos", resolve("192.168.1.20").home?.device?.id)
    }

    @Test
    fun `empty and unknown queries do not resolve`() {
        assertNull(resolve("").home)
        assertNull(resolve("haz magia").home)
    }

    @Test
    fun `resolves spanish smart-home kinds by room`() {
        val light = HomeDevice(
            device = LanDevice(
                id = "lan-wled",
                name = "WLED Escritorio",
                ip = "192.168.1.50",
                kind = LanKind.LIGHT,
            ),
            room = "Oficina",
        )
        val plug = HomeDevice(
            device = LanDevice(
                id = "lan-shelly",
                name = "Shelly Cafetera",
                ip = "192.168.1.51",
                kind = LanKind.SWITCH,
            ),
            room = "Cocina",
        )
        val hub = HomeDevice(
            device = LanDevice(
                id = "lan-ha",
                name = "Home Assistant",
                ip = "192.168.1.90",
                kind = LanKind.HUB,
            ),
            room = "Living",
        )
        val all = devices + listOf(light, plug, hub)
        assertEquals("lan-wled", LanDeviceMatcher.resolve("la luz de la oficina", all).home?.device?.id)
        assertEquals("lan-shelly", LanDeviceMatcher.resolve("el enchufe de la cocina", all).home?.device?.id)
        assertEquals("lan-ha", LanDeviceMatcher.resolve("el hub del living", all).home?.device?.id)
    }
}
