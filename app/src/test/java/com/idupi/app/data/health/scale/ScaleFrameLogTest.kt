package com.idupi.app.data.health.scale

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Capture ring buffer and redacted copy text (polish round T6). */
class ScaleFrameLogTest {

    private fun record(index: Int): ScaleFrameRecord = ScaleFrameRecord(
        productId = 0x4C04,
        frameControl = 0x5948,
        counter = index,
        length = 24,
        encrypted = true,
        objectId = null,
        macSuffix = "D7:29",
        rawHex = "1059044c01????????????",
        isS200 = true,
        capturedAtMillis = index.toLong(),
    )

    @Test
    fun `the capture keeps only the newest two hundred frames`() {
        val log = ScaleFrameLog()

        repeat(205) { log.add(record(it)) }

        val snapshot = log.snapshot()
        assertEquals(200, snapshot.size)
        assertEquals(5, snapshot.first().counter)
        assertEquals(204, snapshot.last().counter)
    }

    @Test
    fun `copy text carries the redacted capture and the mac suffix`() {
        val text = ScaleFrameLog.copyText(listOf(record(3)))

        assertTrue(text.contains("product=0x4C04"))
        assertTrue(text.contains("counter=3"))
        assertTrue(text.contains("mac=…:D7:29"))
        assertTrue(text.contains("raw=1059044c01????????????"))
        assertFalse(text.contains("D0:7B:6F:27:D7:29"))
    }

    @Test
    fun `clear empties the capture`() {
        val log = ScaleFrameLog()
        log.add(record(1))

        log.clear()

        assertTrue(log.snapshot().isEmpty())
        assertEquals(0, log.size())
    }
}
