package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Home model rules: codec, rooms, nicknames, defaults and wire lines. */
class LanHomeTest {

    private fun device(
        id: String = "lan-tv",
        name: String = "LG webOS TV",
        kind: LanKind = LanKind.TV,
        ip: String = "192.168.1.11",
        driver: String? = "lg-webos",
        paired: Boolean = true,
    ) = LanDevice(
        id = id,
        name = name,
        ip = ip,
        kind = kind,
        driver = driver,
        paired = paired,
    )

    @Test
    fun `codec round-trips labels rooms and defaults`() {
        val state = LanHomeState(
            devices = mapOf("lan-tv" to HomeEntry(room = "Living", nickname = "Tele grande")),
            rooms = LanHome.DEFAULT_ROOMS + "Estudio",
            defaults = mapOf(LanHome.defaultKey(LanKind.TV, "Living") to "lan-tv"),
        )
        val decoded = LanHomeCodec.decode(LanHomeCodec.encode(state))
        assertEquals(state, decoded)
    }

    @Test
    fun `codec restores default rooms and drops bad labels`() {
        val decoded = LanHomeCodec.decode(
            """{"devices":{"":{"room":"Living"},"a":{"room":"","nickname":""},"b":{"room":"Cocina"}},"rooms":[]}"""
        )
        assertTrue(decoded.rooms.containsAll(LanHome.DEFAULT_ROOMS))
        assertEquals(1, decoded.devices.size)
        assertEquals("Cocina", decoded.devices["b"]?.room)
        assertEquals(LanHomeState(), LanHomeCodec.decode("not json"))
    }

    @Test
    fun `update sets the default device for the kind and room`() {
        val state = LanHome.update(LanHomeState(), "lan-tv", LanKind.TV, room = "Living")
        assertEquals("Living", state.devices["lan-tv"]?.room)
        assertEquals("lan-tv", LanHome.defaultFor(state, LanKind.TV, "Living"))
        assertNull(LanHome.defaultFor(state, LanKind.SPEAKER, "Living"))
    }

    @Test
    fun `moving rooms releases the old default and keeps the first new owner`() {
        var state = LanHome.update(LanHomeState(), "lan-tv", LanKind.TV, room = "Living")
        state = LanHome.update(state, "lan-tv", LanKind.TV, room = "Cuarto")
        assertNull(LanHome.defaultFor(state, LanKind.TV, "Living"))
        assertEquals("lan-tv", LanHome.defaultFor(state, LanKind.TV, "Cuarto"))

        val second = LanHome.update(state, "lan-tv2", LanKind.TV, room = "Cuarto")
        assertEquals("lan-tv", LanHome.defaultFor(second, LanKind.TV, "Cuarto"))
    }

    @Test
    fun `clear room keeps the nickname and releases its default`() {
        var state = LanHome.update(
            LanHomeState(),
            "lan-tv",
            LanKind.TV,
            room = "Living",
            nickname = "Tele grande",
        )
        state = LanHome.clearRoom(state, "lan-tv", LanKind.TV)
        assertNull(state.devices["lan-tv"]?.room)
        assertEquals("Tele grande", state.devices["lan-tv"]?.nickname)
        assertNull(LanHome.defaultFor(state, LanKind.TV, "Living"))
    }

    @Test
    fun `rooms dedupe by accent and case and respect the cap`() {
        var state = LanHome.addRoom(LanHomeState(), "estudio")
        state = LanHome.addRoom(state, "Estudio")
        assertEquals(1, state.rooms.count { LanHome.normalize(it) == "estudio" })
        val full = (1..LanHome.MAX_ROOMS).fold(LanHomeState()) { acc, index ->
            LanHome.addRoom(acc, "Sala $index")
        }
        assertEquals(LanHome.MAX_ROOMS, full.rooms.size)
    }

    @Test
    fun `group order is the room list and sin habitacion is last`() {
        val tv = device()
        val speaker = device(
            id = "lan-spk",
            name = "Sonos",
            kind = LanKind.SPEAKER,
            ip = "192.168.1.20",
        )
        val loose = device(id = "lan-x", name = "Cosa", ip = "192.168.1.30")
        var state = LanHome.update(LanHomeState(), tv.id, LanKind.TV, room = "Cocina")
        state = LanHome.update(state, speaker.id, LanKind.SPEAKER, room = "Living")
        val groups = LanHome.group(listOf(tv, speaker, loose), state)
        assertEquals(listOf("Living", "Cocina", LanHome.NO_ROOM), groups.map { it.room })
        assertEquals("Sonos", groups[0].devices[0].displayName)
        assertEquals("Cosa", groups.last().devices[0].displayName)
    }

    @Test
    fun `group sorts devices by nickname inside a room`() {
        val one = device(id = "a", name = "TV A")
        val two = device(id = "b", name = "TV B")
        var state = LanHome.update(LanHomeState(), one.id, LanKind.TV, room = "Living", nickname = "Zeta")
        state = LanHome.update(state, two.id, LanKind.TV, room = "Living", nickname = "Alfa")
        val group = LanHome.group(listOf(one, two), state).single()
        assertEquals(listOf("Alfa", "Zeta"), group.devices.map { it.displayName })
    }

    @Test
    fun `wire line has eight columns with dashes for empty fields`() {
        val line = LanWire.line(device(), room = null, nickname = null)
        assertEquals(
            "lan-tv\tLG webOS TV\ttv\t192.168.1.11\tlg-webos\t1\t-\t-",
            line,
        )
        assertEquals(8, line.split('\t').size)
        val named = LanWire.line(device(), room = "Living", nickname = "Tele")
        assertEquals(
            "lan-tv\tLG webOS TV\ttv\t192.168.1.11\tlg-webos\t1\tLiving\tTele",
            named,
        )
    }
}
