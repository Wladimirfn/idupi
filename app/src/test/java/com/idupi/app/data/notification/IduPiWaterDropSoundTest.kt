package com.idupi.app.data.notification

import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.domain.model.InboxSettings
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduPiWaterDropSoundTest {

    @After
    fun reset() {
        IduPiWaterDropSound.setEnabled(true)
    }

    @Test
    fun `the owner switch selects the sound or the silent twin`() {
        IduPiWaterDropSound.setEnabled(true)
        assertEquals("idupi_alerts_v2", IduPiWaterDropSound.channelId("idupi_alerts"))

        IduPiWaterDropSound.setEnabled(false)
        assertEquals("idupi_alerts_v2_silent", IduPiWaterDropSound.channelId("idupi_alerts"))
    }

    @Test
    fun `managed channel covers both twins and the legacy id`() {
        val base = "idupi_calendar"
        assertTrue(IduPiWaterDropSound.isManagedChannel(base, "idupi_calendar"))
        assertTrue(IduPiWaterDropSound.isManagedChannel(base, "idupi_calendar_v2"))
        assertTrue(IduPiWaterDropSound.isManagedChannel(base, "idupi_calendar_v2_silent"))
        assertFalse(IduPiWaterDropSound.isManagedChannel(base, "idupi_other"))
        assertFalse(IduPiWaterDropSound.isManagedChannel(base, null))
    }

    @Test
    fun `both sound switches default to on`() {
        assertTrue(InboxSettings().waterDropNotificationsEnabled)
        assertTrue(IduCarConfig().waterDropSoundEnabled)
    }

    @Test
    fun `the committed wav is a short non-clipping mono 44k asset`() {
        val file = listOf(
            File("src/main/res/raw/idupi_water_drop.wav"),
            File("app/src/main/res/raw/idupi_water_drop.wav"),
        ).firstOrNull { it.isFile }

        assertTrue("idupi_water_drop.wav must exist in res/raw", file != null)
        val bytes = file!!.readBytes()
        assertEquals("RIFF", String(bytes, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(bytes, 8, 4, Charsets.US_ASCII))

        var offset = 12
        var sampleRate = 0
        var channels = 0
        var bits = 0
        var dataSize = -1
        var dataOffset = -1
        val little = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        while (offset + 8 <= bytes.size) {
            val id = String(bytes, offset, 4, Charsets.US_ASCII)
            val size = little.getInt(offset + 4)
            if (id == "fmt ") {
                channels = little.getShort(offset + 10).toInt()
                sampleRate = little.getInt(offset + 12)
                bits = little.getShort(offset + 22).toInt()
            } else if (id == "data") {
                dataSize = size
                dataOffset = offset + 8
                break
            }
            offset += 8 + size + (size and 1)
        }

        assertEquals(1, channels)
        assertEquals(44_100, sampleRate)
        assertEquals(16, bits)
        assertTrue("data chunk expected", dataSize > 0)

        val durationSeconds = dataSize.toDouble() / (sampleRate * channels * (bits / 8))
        assertTrue("duration was $durationSeconds", durationSeconds in 0.35..0.60)

        var peak = 0
        var index = dataOffset
        while (index + 1 < dataOffset + dataSize) {
            val sample = little.getShort(index).toInt()
            if (kotlin.math.abs(sample) > peak) peak = kotlin.math.abs(sample)
            index += 2
        }
        val peakLinear = peak / 32768.0
        assertTrue("peak $peakLinear must be below -5 dBFS", peakLinear < 0.562)
        assertTrue("peak $peakLinear must be near -6 dBFS", peakLinear > 0.45)
    }
}
