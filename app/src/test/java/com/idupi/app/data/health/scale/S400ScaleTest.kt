package com.idupi.app.data.health.scale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * S400 / S400 Pro object 0x6E16 (T3). Verified layout (xiaomi-ble
 * `struct.unpack("<BII")` and the ESPHome S400 docs): profile u8, packed u32,
 * timestamp u32. Packed bits 0-10 are weight in 0.1 kg (0x7FF or 0 = no
 * weight), bits 11-17 store heart rate minus 50 and bits 18-31 impedance in
 * 0.1 ohm.
 *
 * The documented "split" is two complete objects of the same weigh-in: the
 * weight packet with heart rate and 50 kHz impedance, then a final packet with
 * no weight whose impedance is the 250 kHz one. The assembler waits for the
 * final packet and flushes the weight after the 3 s window.
 */
class S400ScaleTest {

    private val timestamp = 1_762_728_842L

    @Test
    fun `a complete object decodes weight heart rate and impedance`() {
        val reading = requireNotNull(
            S400Scale.decode(
                s400(weightTenths = 723, heartRate = 78, impedanceTenths = 5_123)
            )
        )

        assertEquals(2, reading.profile)
        assertEquals(timestamp, reading.timestampSeconds)
        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
        assertEquals(78, requireNotNull(reading.heartRateBpm))
        assertEquals(512.3, requireNotNull(reading.impedanceOhms), 0.0001)
        assertTrue(reading.hasWeight)
    }

    @Test
    fun `the 0x7FF weight sentinel means no weight`() {
        val reading = requireNotNull(
            S400Scale.decode(
                s400(weightTenths = 0x7FF, heartRate = 78, impedanceTenths = 5_123)
            )
        )

        assertNull(reading.weightKg)
        assertFalse(reading.hasWeight)
    }

    @Test
    fun `a zero weight is the final no-weight packet`() {
        val reading = requireNotNull(
            S400Scale.decode(
                s400(weightTenths = 0, heartRate = null, impedanceTenths = 5_030)
            )
        )

        assertNull(reading.weightKg)
        assertEquals(503.0, requireNotNull(reading.impedanceOhms), 0.0001)
    }

    @Test
    fun `absent heart rate and impedance stay null`() {
        val reading = requireNotNull(
            S400Scale.decode(
                s400(weightTenths = 723, heartRate = null, impedanceTenths = null)
            )
        )

        assertNull(reading.heartRateBpm)
        assertNull(reading.impedanceOhms)
        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `a short object is not decoded`() {
        assertNull(S400Scale.decode(ByteArray(8)))
    }

    // --- Two-packet weigh-in ------------------------------------------------

    @Test
    fun `a weight packet with impedance waits for the final packet`() {
        val assembler = ScalePacketAssembler()
        val weight = s400(weightTenths = 723, heartRate = 78, impedanceTenths = 5_580)
        val final = s400(weightTenths = 0, heartRate = null, impedanceTenths = 5_030)

        assertNull(assembler.feedReading("mac", requireNotNull(S400Scale.decode(weight)), 0L))
        val reading = assembler.feedReading(
            "mac",
            requireNotNull(S400Scale.decode(final)),
            500L,
        )

        requireNotNull(reading)
        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
        assertEquals(78, requireNotNull(reading.heartRateBpm))
        assertEquals(558.0, requireNotNull(reading.impedanceOhms), 0.0001)
        assertEquals(0, assembler.pendingCount())
    }

    @Test
    fun `a weight-only packet is final on its own`() {
        val assembler = ScalePacketAssembler()
        val reading = assembler.feedReading(
            "mac",
            requireNotNull(S400Scale.decode(s400(weightTenths = 723, heartRate = null, impedanceTenths = null))),
            0L,
        )

        requireNotNull(reading)
        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `a final packet without a weight is ignored`() {
        val assembler = ScalePacketAssembler()

        assertNull(
            assembler.feedReading(
                "mac",
                requireNotNull(S400Scale.decode(s400(weightTenths = 0, heartRate = null, impedanceTenths = 5_030))),
                0L,
            )
        )
        assertFalse(assembler.hasPending("mac"))
    }

    @Test
    fun `flush delivers a weight whose final packet was lost`() {
        val assembler = ScalePacketAssembler()
        val weight = requireNotNull(
            S400Scale.decode(s400(weightTenths = 723, heartRate = 78, impedanceTenths = 5_580))
        )

        assertNull(assembler.feedReading("mac", weight, 0L))
        assertNull(assembler.flush("mac", 2_999L))
        val reading = requireNotNull(assembler.flush("mac", 3_001L))

        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `takePending delivers the buffered weight when the scan ends`() {
        val assembler = ScalePacketAssembler()
        val weight = requireNotNull(
            S400Scale.decode(s400(weightTenths = 723, heartRate = null, impedanceTenths = 5_580))
        )
        assertNull(assembler.feedReading("mac", weight, 0L))

        assertEquals(
            72.3,
            requireNotNull(requireNotNull(assembler.takePending("mac")).weightKg),
            0.0001,
        )
    }

    @Test
    fun `two devices never share a weigh-in`() {
        val assembler = ScalePacketAssembler()
        val weight = requireNotNull(
            S400Scale.decode(s400(weightTenths = 723, heartRate = null, impedanceTenths = 5_580))
        )
        val final = requireNotNull(
            S400Scale.decode(s400(weightTenths = 0, heartRate = null, impedanceTenths = 5_030))
        )

        assertNull(assembler.feedReading("mac-a", weight, 0L))
        assertNull(assembler.feedReading("mac-b", final, 100L))
        assertTrue(assembler.hasPending("mac-a"))
        assertFalse(assembler.hasPending("mac-b"))
        assertNull(assembler.takePending("mac-b"))
    }

    @Test
    fun `expire drops stale weigh-ins`() {
        val assembler = ScalePacketAssembler()
        val weight = requireNotNull(
            S400Scale.decode(s400(weightTenths = 723, heartRate = null, impedanceTenths = 5_580))
        )
        assembler.feedReading("mac", weight, 0L)

        assembler.expire(3_001L)

        assertEquals(0, assembler.pendingCount())
        assertNull(assembler.flush("mac", 3_001L))
    }

    // --- Fragmented object --------------------------------------------------

    @Test
    fun `fragmented object data is assembled before decoding`() {
        val objectData = s400(weightTenths = 723, heartRate = null, impedanceTenths = null)
        val assembler = ScalePacketAssembler()

        assertNull(
            assembler.feed("mac", tlv(0x6E16, objectData.copyOfRange(0, 4)), 0L)
        )
        val reading = assembler.feed("mac", tlv(0x6E16, objectData.copyOfRange(4, 9)), 500L)

        requireNotNull(reading)
        assertEquals(72.3, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `an object of another id is not treated as a fragment`() {
        val assembler = ScalePacketAssembler()

        assertNull(assembler.feed("mac", tlv(0x1004, ByteArray(2)), 0L))
    }

    private fun s400(weightTenths: Int?, heartRate: Int?, impedanceTenths: Int?): ByteArray {
        var packed = 0L
        if (weightTenths != null) {
            packed = packed or (weightTenths.toLong() and 0x7FF)
        }
        if (heartRate != null) {
            packed = packed or (((heartRate - 50).toLong() and 0x7F) shl 11)
        }
        if (impedanceTenths != null) {
            packed = packed or ((impedanceTenths.toLong() and 0x3FFF) shl 18)
        }
        return byteArrayOf(2) + u32(packed) + u32(timestamp)
    }

    private fun tlv(objectId: Int, data: ByteArray): ByteArray =
        byteArrayOf(
            (objectId and 0xFF).toByte(),
            ((objectId shr 8) and 0xFF).toByte(),
            data.size.toByte(),
        ) + data

    private fun u32(value: Long): ByteArray = ByteArray(4) { index ->
        ((value shr (8 * index)) and 0xFF).toByte()
    }
}
