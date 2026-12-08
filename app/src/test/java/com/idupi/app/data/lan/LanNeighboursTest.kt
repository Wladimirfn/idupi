package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** `/proc/net/arp` parsing for best-effort MAC enrichment (Hogar C3). */
class LanNeighboursTest {

    private val header =
        "IP address       HW type     Flags       HW address            Mask     Device"

    @Test
    fun `parses complete entries and skips the header`() {
        val table = LanNeighbours.parseArp(
            sequenceOf(
                header,
                "192.168.1.3      0x1         0x2         a4:50:46:11:22:33     *        wlan0",
                "192.168.1.9      0x1         0x2         84:00:ec:aa:bb:cc     *        wlan0",
            )
        )
        assertEquals("A4:50:46:11:22:33", table["192.168.1.3"])
        assertEquals("84:00:EC:AA:BB:CC", table["192.168.1.9"])
    }

    @Test
    fun `incomplete flags and unknown macs are ignored`() {
        val table = LanNeighbours.parseArp(
            sequenceOf(
                "192.168.1.9  0x1  0x0  00:00:00:00:00:00  *  wlan0",
                "192.168.1.2  0x1  0x2  aa:bb:cc:dd:ee:ff  *  wlan0",
                "bad line",
                "not-an-ip  0x1  0x2  aa:bb:cc:dd:ee:ff  *  wlan0",
            )
        )
        assertEquals(setOf("192.168.1.2"), table.keys)
        assertEquals("AA:BB:CC:DD:EE:FF", table["192.168.1.2"])
    }

    @Test
    fun `read never throws on a platform that hides arp`() {
        // Android 10+ usually blocks the file; the contract is an empty map.
        assertTrue(LanNeighbours.read().values.all { LanRegistry.macOrNull(it) != null })
    }
}
