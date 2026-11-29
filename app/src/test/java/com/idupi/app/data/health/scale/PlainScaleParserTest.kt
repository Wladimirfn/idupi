package com.idupi.app.data.health.scale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Clean-room parsers for the two plaintext scale services (T3):
 *
 * - Mi Smart Scale, service 0x181D, 10 bytes: byte 0 flags (bit 0 lb,
 *   bit 4 jin, bit 5 stabilized, bit 7 removed), weight u16 LE bytes 1-2,
 *   kg = raw / 200.
 * - Body Composition, service 0x181B, 13 bytes: byte 0 bit 0 lb; byte 1
 *   bit 1 impedance, bit 5 stabilized, bit 6 jin, bit 7 removed; impedance
 *   u16 LE bytes 9-10 (0.1 ohm); weight u16 LE bytes 11-12, kg = raw / 200.
 *
 * The jin unit is deliberately not converted: the research says the
 * conversion differs between implementations, so it must not be guessed.
 */
class PlainScaleParserTest {

    // --- Mi Smart Scale (0x181D) -------------------------------------------

    @Test
    fun `the mi scale frame decodes a stable weight in kilograms`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_MI_SCALE,
                miScale(flags = 0x20, rawWeight = 12_450),
            )
        )

        assertEquals(ScaleFamily.MI_SMART_SCALE, reading.family)
        assertEquals(ScaleUnit.KG, reading.unit)
        assertEquals(12_450, reading.rawWeight)
        assertEquals(62.25, requireNotNull(reading.weightKg), 0.0001)
        assertTrue(reading.stabilized)
        assertFalse(reading.removed)
        assertNull(reading.impedanceOhms)
        assertTrue(reading.isSaveable)
    }

    @Test
    fun `the mi scale frame converts pounds to kilograms`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_MI_SCALE,
                miScale(flags = 0x21, rawWeight = 10_000),
            )
        )

        assertEquals(ScaleUnit.LB, reading.unit)
        assertEquals(100.0, reading.rawWeight / 100.0, 0.0001)
        assertEquals(45.359237, requireNotNull(reading.weightKg), 0.0001)
        assertTrue(reading.isSaveable)
    }

    @Test
    fun `an unstable mi scale frame is decoded but not saveable`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_MI_SCALE,
                miScale(flags = 0x00, rawWeight = 12_450),
            )
        )

        assertFalse(reading.stabilized)
        assertFalse(reading.isSaveable)
        assertEquals(62.25, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `a removed mi scale frame is decoded but not saveable`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_MI_SCALE,
                miScale(flags = 0xA0, rawWeight = 12_450),
            )
        )

        assertTrue(reading.removed)
        assertFalse(reading.isSaveable)
    }

    @Test
    fun `the jin unit is reported and never converted`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_MI_SCALE,
                miScale(flags = 0x30, rawWeight = 1_000),
            )
        )

        assertEquals(ScaleUnit.JIN, reading.unit)
        assertNull(reading.weightKg)
        assertEquals("unidad jin no soportada", reading.note)
        assertFalse(reading.isSaveable)
    }

    // --- Body Composition (0x181B) -----------------------------------------

    @Test
    fun `body composition decodes weight and impedance`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                bodyComposition(flags0 = 0x00, flags1 = 0x22, impedanceRaw = 5_123, weightRaw = 7_000),
            )
        )

        assertEquals(ScaleFamily.BODY_COMPOSITION, reading.family)
        assertEquals(ScaleUnit.KG, reading.unit)
        assertEquals(35.0, requireNotNull(reading.weightKg), 0.0001)
        assertEquals(512.3, requireNotNull(reading.impedanceOhms), 0.0001)
        assertTrue(reading.stabilized)
        assertTrue(reading.isSaveable)
    }

    @Test
    fun `body composition without the impedance flag has no impedance`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                bodyComposition(flags0 = 0x00, flags1 = 0x20, impedanceRaw = 5_123, weightRaw = 7_000),
            )
        )

        assertNull(reading.impedanceOhms)
    }

    @Test
    fun `body composition converts pounds to kilograms`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                bodyComposition(flags0 = 0x01, flags1 = 0x20, impedanceRaw = null, weightRaw = 7_000),
            )
        )

        assertEquals(ScaleUnit.LB, reading.unit)
        assertEquals(31.751466, requireNotNull(reading.weightKg), 0.0001)
    }

    @Test
    fun `body composition reports jin without converting`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                bodyComposition(flags0 = 0x00, flags1 = 0x60, impedanceRaw = null, weightRaw = 1_000),
            )
        )

        assertEquals(ScaleUnit.JIN, reading.unit)
        assertNull(reading.weightKg)
        assertEquals("unidad jin no soportada", reading.note)
        assertFalse(reading.isSaveable)
    }

    @Test
    fun `body composition flags removal`() {
        val reading = requireNotNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                bodyComposition(flags0 = 0x00, flags1 = 0xA0, impedanceRaw = null, weightRaw = 7_000),
            )
        )

        assertTrue(reading.removed)
        assertFalse(reading.isSaveable)
    }

    // --- Shape guards ------------------------------------------------------

    @Test
    fun `truncated and unknown service frames are rejected`() {
        assertNull(PlainScaleParser.parse(XiaomiScaleModels.SERVICE_MI_SCALE, byteArrayOf(0x20, 0x01)))
        assertNull(
            PlainScaleParser.parse(
                XiaomiScaleModels.SERVICE_BODY_COMPOSITION,
                ByteArray(12),
            )
        )
        assertNull(PlainScaleParser.parse("0000180f-0000-1000-8000-00805f9b34fb", ByteArray(10)))
    }

    private fun miScale(flags: Int, rawWeight: Int): ByteArray =
        ByteArray(10).also { data ->
            data[0] = flags.toByte()
            data[1] = (rawWeight and 0xFF).toByte()
            data[2] = ((rawWeight shr 8) and 0xFF).toByte()
        }

    private fun bodyComposition(
        flags0: Int,
        flags1: Int,
        impedanceRaw: Int?,
        weightRaw: Int,
    ): ByteArray = ByteArray(13).also { data ->
        data[0] = flags0.toByte()
        data[1] = flags1.toByte()
        if (impedanceRaw != null) {
            data[9] = (impedanceRaw and 0xFF).toByte()
            data[10] = ((impedanceRaw shr 8) and 0xFF).toByte()
        }
        data[11] = (weightRaw and 0xFF).toByte()
        data[12] = ((weightRaw shr 8) and 0xFF).toByte()
    }
}
