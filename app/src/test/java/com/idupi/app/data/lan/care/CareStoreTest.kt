package com.idupi.app.data.lan.care

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Care persistence, revert planning, adb targets and output cap (T6/T7). */
class CareStoreTest {

    private fun record(
        setting: String,
        original: String?,
        method: String = "ssap",
        key: String = "lg.promotion.ssap",
    ) = CareRecord(
        deviceId = "lan-lg",
        key = key,
        setting = setting,
        original = original,
        appliedAt = 100L,
        method = method,
    )

    @Test
    fun `codec round-trips records and adb targets`() {
        val state = CareState(
            records = listOf(record("homePromotion", "on")),
            adbTargets = mapOf("lan-gtv" to AdbTarget("192.168.1.40", 4444)),
        )
        assertEquals(state, CareCodec.decode(CareCodec.encode(state)))
    }

    @Test
    fun `codec drops blank records and invalid targets`() {
        val decoded = CareCodec.decode(
            """{"records":[{"deviceId":"","key":"k","setting":"s","original":"on","appliedAt":1,"method":"ssap"},""" +
                """{"deviceId":"lan","key":"","setting":"s","original":"on","appliedAt":1,"method":"ssap"}],""" +
                """"adbTargets":{"x":{"host":"","port":5555},"y":{"host":"10.0.0.2","port":70000}}}"""
        )
        assertTrue(decoded.records.isEmpty())
        assertTrue(decoded.adbTargets.isEmpty())
        assertEquals(CareState(), CareCodec.decode(null))
        assertEquals(CareState(), CareCodec.decode("not json"))
    }

    @Test
    fun `revert plan writes the exact originals and skips unknown ones`() {
        val plan = CareRevert.plan(
            listOf(
                record("homePromotion", "on"),
                record("screenSaverAd", null),
                record("adCookie", "default"),
            )
        )
        assertEquals(
            listOf(
                RevertWrite("lg.promotion.ssap", "homePromotion", "on"),
                RevertWrite("lg.promotion.ssap", "adCookie", "default"),
            ),
            plan,
        )
    }

    @Test
    fun `adb revert only enables packages that were enabled`() {
        val records = listOf(
            record("com.google.android.feedback", "enabled", method = "adb", key = "gtv.telemetry.adb"),
            record("com.google.android.tv.remotecontrol.logging", "disabled", method = "adb", key = "gtv.telemetry.adb"),
        )
        assertEquals(
            listOf("com.google.android.feedback"),
            CareRevert.adbEnablePlan(records),
        )
        assertEquals(
            listOf("com.google.android.tv.remotecontrol.logging"),
            CareRevert.adbLeaveDisabled(records),
        )
    }

    @Test
    fun `merging a second apply keeps the first original`() {
        val first = record("homePromotion", "on")
        val second = record("homePromotion", "off")
        val merged = CareRecords.merge(listOf(first), listOf(second))
        assertEquals(listOf(first), merged)
        assertEquals("on", CareRevert.plan(merged).single().value)
    }

    @Test
    fun `adb targets parse private hosts and the classic port fallback`() {
        assertNull(AdbTargets.parsePort(null))
        assertEquals(4444, AdbTargets.parsePort(4444))
        assertNull(AdbTargets.parsePort(0))
        assertNull(AdbTargets.parsePort(65536))

        assertEquals("192.168.1.40", AdbTargets.parseHost(" 192.168.1.40 "))
        assertEquals("tv.local", AdbTargets.parseHost("tv.local"))
        assertNull(AdbTargets.parseHost("8.8.8.8"))
        assertNull(AdbTargets.parseHost("not a host"))
        assertNull(AdbTargets.parseHost(""))

        assertEquals(
            AdbTarget("192.168.1.40", 5555),
            AdbTargets.target("192.168.1.40", null, null),
        )
        assertEquals(
            AdbTarget("tv.local", 37000),
            AdbTargets.target("192.168.1.40", "tv.local", 37000),
        )
    }

    @Test
    fun `output cap leaves short text and cuts long output`() {
        assertEquals("hola", CareOutput.cap("hola"))
        val long = "x".repeat(CareOutput.MAX_CHARS + 100)
        val capped = CareOutput.cap(long)
        assertTrue(capped.length > CareOutput.MAX_CHARS)
        assertTrue(capped.endsWith("(recortado a ${CareOutput.MAX_CHARS} caracteres)"))
        assertEquals(CareOutput.MAX_CHARS, capped.substringBefore("\n…").length)
    }
}
