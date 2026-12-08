package com.idupi.app.data.lan

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Offline MAC-OUI lookup, private-MAC detection and the bundled table (C3). */
class OuiVendorTest {

    private val table = OuiVendor.parse(
        sequenceOf(
            "0005C9\tLG",
            "0000F0\tSamsung",
            "8400EC\tShelly",
            "not-a-prefix\tBroken",
            "000D4B\t",
            "",
        )
    )

    @Test
    fun `lookup normalizes every MAC spelling`() {
        assertEquals("LG", table.vendorOf("00:05:C9:11:22:33"))
        assertEquals("LG", table.vendorOf("00-05-c9-11-22-33"))
        assertEquals("LG", table.vendorOf("0005c9112233"))
        assertEquals("Samsung", table.vendorOf("0000F0AABBCC"))
        assertNull(table.vendorOf("02:11:22:33:44:55"))
        assertNull(table.vendorOf(null))
        assertNull(table.vendorOf("not a mac"))
    }

    @Test
    fun `locally administered addresses are private not unknown`() {
        // 0x02 bit set: randomized phone/PC address.
        assertTrue(OuiVendor.isLocallyAdministered("DA:A1:19:00:00:01"))
        assertTrue(OuiVendor.isLocallyAdministered("02:00:00:00:00:01"))
        assertFalse(OuiVendor.isLocallyAdministered("00:05:C9:11:22:33"))
        assertFalse(OuiVendor.isLocallyAdministered(null))
        assertEquals(
            OuiVendor.PRIVATE_LABEL,
            table.label("DA:A1:19:00:00:01"),
        )
        assertEquals("LG", table.label("00:05:C9:11:22:33"))
        assertNull(table.label(null))
    }

    @Test
    fun `all-zero OUI is a privacy placeholder`() {
        assertTrue(OuiVendor.isLocallyAdministered("00:00:00:00:00:00"))
        assertEquals(OuiVendor.PRIVATE_LABEL, table.label("00:00:00:00:00:00"))
    }

    @Test
    fun `bad lines are skipped and the prefix keeps the first vendor`() {
        val parsed = OuiVendor.parse(
            sequenceOf("0005C9\tLG", "0005C9\tOtro", "12345\tCorto", "00000G\tHex raro")
        )
        assertEquals("LG", parsed.vendorOf("00:05:C9:00:00:00"))
    }

    @Test
    fun `bundled asset is small sorted and covers the listed vendors`() {
        val asset = File("src/main/assets/lan/oui_prefixes.tsv")
        assertTrue(
            "OUI asset missing at ${asset.absolutePath}; regenerate with tools/gen_oui_prefixes.py",
            asset.isFile,
        )
        val lines = asset.readLines().filter { it.isNotBlank() }
        assertTrue("table should stay compact, was ${lines.size}", lines.size in 500..20_000)
        assertTrue("table should stay small on disk", asset.length() < 512 * 1024)

        val parsed = OuiVendor.parse(asset.readLines().asSequence())
        assertEquals("LG", parsed.vendorOf("00:05:C9:00:00:00"))
        assertEquals("Samsung", parsed.vendorOf("00:00:F0:00:00:00"))
        assertEquals("Xiaomi", parsed.vendorOf("00:9E:C8:00:00:00"))
        assertEquals("Shelly", parsed.vendorOf("84:00:EC:00:00:00"))
        assertEquals("Roku", parsed.vendorOf("00:0D:4B:00:00:00"))

        val prefixes = lines.map { it.substringBefore('\t') }
        assertEquals(prefixes.sorted(), prefixes)
    }
}
