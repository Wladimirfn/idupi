package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Magic packet, targets and send plan for TV power-on (Hogar C2). */
class WakeOnLanTest {

    @Test
    fun `magic packet is six FF then the mac sixteen times`() {
        val packet = WakeOnLan.magicPacket("AA:BB:CC:DD:EE:FF")!!
        assertEquals(102, packet.size)
        for (index in 0 until 6) assertEquals(0xFF.toByte(), packet[index])
        repeat(16) { round ->
            assertEquals(0xAA.toByte(), packet[6 + round * 6])
            assertEquals(0xFF.toByte(), packet[6 + round * 6 + 5])
        }
    }

    @Test
    fun `magic packet normalizes a bare hex mac and rejects garbage`() {
        assertEquals(
            WakeOnLan.magicPacket("AA:BB:CC:DD:EE:FF")!!.toList(),
            WakeOnLan.magicPacket("aabbccddeeff")!!.toList(),
        )
        assertNull(WakeOnLan.magicPacket("no es una mac"))
    }

    @Test
    fun `targets are subnet broadcast, limited broadcast and the unicast`() {
        assertEquals(
            listOf("192.168.1.255", "255.255.255.255", "192.168.1.9"),
            WakeOnLan.targets("192.168.1.9"),
        )
    }

    @Test
    fun `targets skip a non-private address`() {
        assertEquals(listOf("255.255.255.255"), WakeOnLan.targets("8.8.8.8"))
    }

    @Test
    fun `subnet broadcast keeps the first three octets`() {
        assertEquals("10.0.5.255", WakeOnLan.subnetBroadcast("10.0.5.20"))
        assertNull(WakeOnLan.subnetBroadcast("not an ip"))
    }

    @Test
    fun `plan covers every target on both ports`() {
        val plan = WakeOnLan.plan("192.168.1.9")
        assertEquals(WakeOnLan.targets("192.168.1.9").size * 2, plan.size)
        assertTrue(plan.all { it.port == 9 || it.port == 7 })
        assertTrue(WakeOnLan.PORTS.containsAll(listOf(9, 7)))
    }

    @Test
    fun `macBytes returns six bytes or null`() {
        assertEquals(6, WakeOnLan.macBytes("AA:BB:CC:DD:EE:FF")?.size)
        assertNull(WakeOnLan.macBytes("nope"))
    }
}
