package com.idupi.app.data.vehicle.nav

import java.util.Calendar
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarNavRecorderPolicyTest {

    @Test
    fun `records the two navigation packages`() {
        assertTrue(IduCarNavRecorderPolicy.shouldRecord("com.waze", category = null))
        assertTrue(
            IduCarNavRecorderPolicy.shouldRecord(
                "com.google.android.apps.maps",
                category = null,
            ),
        )
    }

    @Test
    fun `records any notification the system marks as navigation`() {
        assertTrue(
            IduCarNavRecorderPolicy.shouldRecord(
                packageName = "com.example.other",
                category = IduCarNavRecorderPolicy.CATEGORY_NAVIGATION,
            ),
        )
    }

    @Test
    fun `ignores unrelated packages and categories`() {
        assertFalse(IduCarNavRecorderPolicy.shouldRecord("com.example.chat", category = "msg"))
        assertFalse(IduCarNavRecorderPolicy.shouldRecord(null, category = null))
    }

    @Test
    fun `keeps the newest lines when the file passes the cap`() {
        val lines = (1..2_500).map { "line-$it" }

        val kept = IduCarNavRecorderPolicy.keepLastLines(lines)

        assertEquals(IduCarNavRecorderPolicy.MAX_LINES_PER_FILE, kept.size)
        assertEquals("line-501", kept.first())
        assertEquals("line-2500", kept.last())
    }

    @Test
    fun `files under the cap are untouched`() {
        val lines = listOf("a", "b", "c")

        assertEquals(lines, IduCarNavRecorderPolicy.keepLastLines(lines))
    }

    @Test
    fun `prunes the oldest files beyond seven`() {
        val names = (1..8).map { "nav-2026010$it.jsonl" }

        assertEquals(
            listOf("nav-20260101.jsonl"),
            IduCarNavRecorderPolicy.filesToPrune(names),
        )
    }

    @Test
    fun `exactly seven files are all kept`() {
        val names = (1..7).map { "nav-2026010$it.jsonl" }

        assertTrue(IduCarNavRecorderPolicy.filesToPrune(names).isEmpty())
    }

    @Test
    fun `the file name follows the local calendar day`() {
        val wallMillis = 1_700_000_000_000L
        val calendar = Calendar.getInstance().apply { timeInMillis = wallMillis }
        val expected = String.format(
            Locale.US,
            "nav-%04d%02d%02d.jsonl",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )

        assertEquals(expected, IduCarNavRecorderPolicy.fileNameFor(wallMillis))
        assertTrue(IduCarNavRecorderPolicy.isRecordingFile(expected))
    }

    @Test
    fun `a posted line carries every field and a null parse`() {
        val line = IduCarNavRecorderLine.build(
            wallMillis = 123L,
            notification = IduCarNavNotification(
                packageName = "com.waze",
                category = "navigation",
                title = "gira \"ya\"",
                text = "hacia Av. X",
                subText = null,
                bigText = "En 300 m",
                infoText = null,
                ongoing = true,
            ),
            channelId = "navigation",
            hasLargeIcon = true,
            turn = null,
            event = IduCarNavRecorderPolicy.EVENT_POSTED,
        )

        assertTrue(line.contains("\"wallMillis\":123"))
        assertTrue(line.contains("\"package\":\"com.waze\""))
        assertTrue(line.contains("\"title\":\"gira \\\"ya\\\"\""))
        assertTrue(line.contains("\"subText\":null"))
        assertTrue(line.contains("\"hasLargeIcon\":true"))
        assertTrue(line.contains("\"parsed\":null"))
        assertTrue(line.contains("\"event\":\"posted\""))
    }

    @Test
    fun `a parsed line carries the maneuver and exit`() {
        val line = IduCarNavRecorderLine.build(
            wallMillis = 123L,
            notification = IduCarNavNotification(packageName = "com.waze"),
            channelId = null,
            hasLargeIcon = false,
            turn = IduCarNextTurn(
                maneuver = IduCarManeuver.ROUNDABOUT,
                distanceMeters = 350,
                street = "Av. \"X\"",
                roundaboutExit = 2,
                source = IduCarNavSource.WAZE,
                updatedElapsedMillis = 42L,
            ),
            event = IduCarNavRecorderPolicy.EVENT_REMOVED,
        )

        assertTrue(line.contains("\"maneuver\":\"ROUNDABOUT\""))
        assertTrue(line.contains("\"distanceMeters\":350"))
        assertTrue(line.contains("\"street\":\"Av. \\\"X\\\"\""))
        assertTrue(line.contains("\"roundaboutExit\":2"))
        assertTrue(line.contains("\"source\":\"WAZE\""))
        assertTrue(line.contains("\"event\":\"removed\""))
    }
}
