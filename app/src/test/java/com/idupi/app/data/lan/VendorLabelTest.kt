package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Brand display rules and neighbour-table enrichment (Hogar C3). */
class VendorLabelTest {

    private fun device(
        name: String = "XP1GE",
        ip: String = "192.168.1.9",
        kind: LanKind = LanKind.OTHER,
        mac: String? = null,
        vendor: String? = null,
        services: List<String> = emptyList(),
        ports: List<Int> = emptyList(),
    ) = LanDevice(
        id = "lan-x",
        name = name,
        ip = ip,
        kind = kind,
        mac = mac,
        vendor = vendor,
        services = services,
        ports = ports,
    )

    @Test
    fun `cryptic OEM names are detected`() {
        assertTrue(VendorLabel.isCryptic("XP1GE", "192.168.1.9"))
        assertTrue(VendorLabel.isCryptic("GoogleTV0657", "192.168.1.4"))
        assertTrue(VendorLabel.isCryptic("192.168.1.9", "192.168.1.9"))
        assertTrue(VendorLabel.isCryptic("  ", "192.168.1.9"))
        // A readable name already carries the brand.
        org.junit.Assert.assertFalse(VendorLabel.isCryptic("LG webOS TV E533", "192.168.1.5"))
        org.junit.Assert.assertFalse(VendorLabel.isCryptic("Sala", "192.168.1.6"))
    }

    @Test
    fun `brand line appears only for cryptic names and known vendors`() {
        assertEquals(
            "Marca: LG",
            VendorLabel.brandLine(device(name = "XP1GE", vendor = "LG")),
        )
        // Readable name: no duplicate brand.
        assertNull(VendorLabel.brandLine(device(name = "TV del living", vendor = "LG")))
        // Unknown OUI: nothing invented.
        assertNull(VendorLabel.brandLine(device(name = "XP1GE", vendor = null)))
        assertEquals(
            "Marca: ${OuiVendor.PRIVATE_LABEL}",
            VendorLabel.brandLine(device(name = "SM-X1", vendor = OuiVendor.PRIVATE_LABEL)),
        )
    }

    @Test
    fun `enrichment fills the mac from arp and resolves the brand`() {
        val ouis = OuiVendor.parse(sequenceOf("0005C9\tLG", "0000F0\tSamsung"))
        val enriched = ouis.enrich(
            listOf(device(ip = "192.168.1.10"), device(ip = "192.168.1.20")),
            mapOf("192.168.1.10" to "00:05:C9:11:22:33"),
        )
        assertEquals("00:05:C9:11:22:33", enriched[0].mac)
        assertEquals("LG", enriched[0].vendor)
        // No MAC anywhere: left untouched, nothing invented.
        assertNull(enriched[1].mac)
        assertNull(enriched[1].vendor)
        assertEquals(LanKind.OTHER, enriched[1].kind)
    }

    @Test
    fun `lg brand plus airplay makes a cryptic name a tv`() {
        val ouis = OuiVendor.parse(sequenceOf("0005C9\tLG"))
        val enriched = ouis.enrich(
            listOf(device(ip = "192.168.1.9", ports = listOf(7000))),
            mapOf("192.168.1.9" to "00:05:C9:AA:BB:CC"),
        )
        assertEquals(LanKind.TV, enriched[0].kind)
        assertEquals("LG", enriched[0].vendor)
    }

    @Test
    fun `an already assigned kind is never downgraded`() {
        val ouis = OuiVendor.parse(sequenceOf("0000F0\tSamsung"))
        val enriched = ouis.enrich(
            listOf(device(kind = LanKind.SPEAKER)),
            mapOf("192.168.1.9" to "00:00:F0:AA:BB:CC"),
        )
        assertEquals(LanKind.SPEAKER, enriched[0].kind)
        assertEquals("Samsung", enriched[0].vendor)
    }
}
