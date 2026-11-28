package com.idupi.app.data.health.scale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * MiBeacon frame parsing and MAC redaction (polish round T6).
 *
 * The S200 vectors come from xiaomi-ble's `test_Xiaomi_Scale_S200_MJTZC02YM`
 * (https://github.com/Bluetooth-Devices/xiaomi-ble/blob/main/tests/test_parser.py).
 */
class MiBeaconFrameTest {

    private val address = hex("d07b6f27d729")

    @Test
    fun `the S200 encrypted frame parses its header`() {
        val frame = MiBeacon.parse(hex(S200_ENCRYPTED), address)

        requireNotNull(frame)
        assertEquals(0x4C04, frame.productId)
        assertEquals(0x5948, frame.frameControl)
        assertEquals(1, frame.counter)
        assertEquals(5, frame.version)
        assertEquals(2, frame.authMode)
        assertTrue(frame.registered)
        assertTrue(frame.hasObject)
        assertFalse(frame.hasCapability)
        assertFalse(frame.hasMac)
        assertTrue(frame.encrypted)
        assertNull(frame.objectId)
        assertEquals("D7:29", frame.macSuffix)
        assertEquals(S200_ENCRYPTED, frame.rawHex)
        assertEquals(24, frame.rawLength)
        assertTrue(frame.isS200)
    }

    @Test
    fun `the S200 idle frame has no object and redacts its embedded MAC`() {
        val frame = MiBeacon.parse(hex(S200_IDLE), address)

        requireNotNull(frame)
        assertEquals(0x4C04, frame.productId)
        assertEquals(0x5910, frame.frameControl)
        assertFalse(frame.hasObject)
        assertFalse(frame.encrypted)
        assertTrue(frame.hasMac)
        assertNull(frame.objectId)
        assertEquals("D7:29", frame.macSuffix)
        assertTrue(frame.rawHex, frame.rawHex.contains("??"))
        assertFalse(frame.rawHex.contains("29d7276f7bd0"))
        assertTrue(frame.isS200)
    }

    @Test
    fun `a plaintext frame with capability exposes the object id`() {
        val frame = MiBeacon.parse(plaintextFrame(), null)

        requireNotNull(frame)
        assertTrue(frame.hasMac)
        assertTrue(frame.hasCapability)
        assertTrue(frame.hasObject)
        assertFalse(frame.encrypted)
        assertEquals(MiBeacon.OBJECT_WEIGHT, frame.objectId)
        assertEquals(0x2A, frame.counter)
        assertEquals("EE:FF", frame.macSuffix)
        assertTrue(frame.rawHex, frame.rawHex.contains("??"))
        assertFalse(frame.rawHex.contains("ffeeddccbbaa"))
        assertFalse(frame.rawHex.contains("aabbccddeeff"))
    }

    @Test
    fun `a capability io byte shifts the object but not the redaction`() {
        val frame = MiBeacon.parse(plaintextFrame(capabilityIo = true), null)

        requireNotNull(frame)
        assertTrue(frame.hasCapability)
        assertEquals(MiBeacon.OBJECT_WEIGHT, frame.objectId)
    }

    @Test
    fun `other products are not the S200`() {
        val other = plaintextFrame(productId = 0x3BD5)

        assertFalse(requireNotNull(MiBeacon.parse(other, null)).isS200)
    }

    @Test
    fun `truncated frames are rejected`() {
        assertNull(MiBeacon.parse(byteArrayOf(0x48, 0x59)))
    }

    @Test
    fun `every S200 product id is recognized`() {
        listOf(0x45C9, 0x4C04, 0x4DCB).forEach { productId ->
            val frame = requireNotNull(MiBeacon.parse(plaintextFrame(productId = productId), null))
            assertTrue(frame.isS200)
        }
    }

    private fun plaintextFrame(
        productId: Int = 0x4C04,
        capabilityIo: Boolean = false,
    ): ByteArray {
        val header = mutableListOf<Byte>()
        header += 0x70
        header += 0x51 // v5, registered, object, capability, MAC, plaintext
        header += (productId and 0xFF).toByte()
        header += ((productId shr 8) and 0xFF).toByte()
        header += 0x2A
        header += byteArrayOf(0xFF.toByte(), 0xEE.toByte(), 0xDD.toByte(), 0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte()).toList()
        header += if (capabilityIo) 0x20 else 0x00
        if (capabilityIo) header += 0x01
        header += listOf<Byte>(0x16, 0x4E, 0x09, 0x01, 0x51, 0x18, 0x00, 0x00, 0x8A.toByte(), 0x1B, 0x11, 0x69)
        return header.toByteArray()
    }

    private fun hex(value: String): ByteArray =
        ByteArray(value.length / 2) { index ->
            value.substring(index * 2, index * 2 + 2).toInt(16).toByte()
        }

    private companion object {
        const val S200_ENCRYPTED =
            "4859044c019a80a275939010f0abc4fadc0600003d29c044"
        const val S200_IDLE = "1059044c0129d7276f7bd0"
    }
}
