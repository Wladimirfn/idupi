package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Fuzzy device lookup for the `devices` command (lan-devices T1). */
class LanDeviceMatcherTest {

    private val tv = LanDevice(
        id = "lan-tv",
        name = "LG webOS TV E533",
        ip = "192.168.1.11",
        kind = LanKind.TV,
    )
    private val speaker = LanDevice(
        id = "lan-spk",
        name = "Sonos del salón",
        ip = "192.168.1.20",
        kind = LanKind.SPEAKER,
    )
    private val devices = listOf(tv, speaker)

    @Test
    fun `exact id and ip win`() {
        assertEquals("lan-tv", LanDeviceMatcher.resolve("lan-tv", devices).device?.id)
        assertEquals("lan-spk", LanDeviceMatcher.resolve("192.168.1.20", devices).device?.id)
    }

    @Test
    fun `names and models match loosely`() {
        assertEquals("lan-tv", LanDeviceMatcher.resolve("e533", devices).device?.id)
        assertEquals("lan-tv", LanDeviceMatcher.resolve("lg e533", devices).device?.id)
        assertEquals("lan-spk", LanDeviceMatcher.resolve("sonos", devices).device?.id)
        assertEquals("lan-spk", LanDeviceMatcher.resolve("sonos salón", devices).device?.id)
    }

    @Test
    fun `unknown names do not resolve`() {
        val match = LanDeviceMatcher.resolve("tele", devices)
        assertNull(match.device)
        assertNull(LanDeviceMatcher.resolve("", devices).device)
    }

    @Test
    fun `two similar devices are ambiguous`() {
        val one = tv.copy(id = "lan-1", name = "LG TV")
        val two = tv.copy(id = "lan-2", name = "LG TV salón", ip = "192.168.1.12")
        val match = LanDeviceMatcher.resolve("lg tv", listOf(one, two))
        assertNull(match.device)
        assertTrue(match.ambiguous)
        assertEquals(2, match.candidates.size)
    }
}
