package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarSignalBusTest {

    private fun bus() = IduCarSignalBus(clock = { 0L })

    @Test
    fun `the car sensors win over GPS and OBD`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 30f, IduCarSignalSource.GPS, atMillis = 1_000L)
        assertEquals(30f, bus.value(IduCarSignal.SPEED_KMH, 1_000L))
        assertEquals(IduCarSignalSource.GPS, bus.source(IduCarSignal.SPEED_KMH, 1_000L))

        bus.publish(IduCarSignal.SPEED_KMH, 45f, IduCarSignalSource.OBD, atMillis = 1_000L)
        assertEquals(45f, bus.value(IduCarSignal.SPEED_KMH, 1_000L))
        assertEquals(IduCarSignalSource.OBD, bus.source(IduCarSignal.SPEED_KMH, 1_000L))

        bus.publish(IduCarSignal.SPEED_KMH, 52f, IduCarSignalSource.CAR, atMillis = 1_000L)
        assertEquals(52f, bus.value(IduCarSignal.SPEED_KMH, 1_000L))
        assertEquals(IduCarSignalSource.CAR, bus.source(IduCarSignal.SPEED_KMH, 1_000L))
    }

    @Test
    fun `a stale OBD reading does not hide live GPS in the snapshot`() {
        var now = 1_000L
        val bus = IduCarSignalBus(clock = { now })
        bus.publish(IduCarSignal.SPEED_KMH, 0f, IduCarSignalSource.OBD, atMillis = 1_000L)
        now = 60_000L
        bus.publish(IduCarSignal.SPEED_KMH, 50f, IduCarSignalSource.GPS, atMillis = 60_000L)

        val reading = bus.snapshot.value.fresh(IduCarSignal.SPEED_KMH, 60_000L)
        assertEquals(50f, reading?.value)
        assertEquals(IduCarSignalSource.GPS, reading?.source)
    }

    @Test
    fun `clearing OBD falls back to GPS`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 30f, IduCarSignalSource.GPS, atMillis = 2_000L)
        bus.publish(IduCarSignal.SPEED_KMH, 44f, IduCarSignalSource.OBD, atMillis = 2_000L)
        assertEquals(IduCarSignalSource.OBD, bus.source(IduCarSignal.SPEED_KMH, 2_000L))

        bus.publish(IduCarSignal.SPEED_KMH, null, IduCarSignalSource.OBD, atMillis = 2_100L)
        assertEquals(30f, bus.value(IduCarSignal.SPEED_KMH, 2_100L))
        assertEquals(IduCarSignalSource.GPS, bus.source(IduCarSignal.SPEED_KMH, 2_100L))

        bus.clear(IduCarSignalSource.GPS)
        assertNull(bus.value(IduCarSignal.SPEED_KMH, 2_100L))
        assertNull(bus.source(IduCarSignal.SPEED_KMH, 2_100L))
    }

    @Test
    fun `a source older than five seconds is ignored`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 60f, IduCarSignalSource.GPS, atMillis = 10_000L)

        assertEquals(60f, bus.value(IduCarSignal.SPEED_KMH, 15_000L))
        assertNull(bus.value(IduCarSignal.SPEED_KMH, 15_001L))
        assertNull(bus.source(IduCarSignal.SPEED_KMH, 15_001L))
    }

    @Test
    fun `a fresh lower priority source beats a stale higher priority one`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 80f, IduCarSignalSource.CAR, atMillis = 1_000L)
        bus.publish(IduCarSignal.SPEED_KMH, 50f, IduCarSignalSource.GPS, atMillis = 8_000L)

        assertEquals(50f, bus.value(IduCarSignal.SPEED_KMH, 8_000L))
        assertEquals(IduCarSignalSource.GPS, bus.source(IduCarSignal.SPEED_KMH, 8_000L))
    }

    @Test
    fun `the snapshot exposes the winning reading with its timestamp`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 30f, IduCarSignalSource.GPS, atMillis = 3_000L)
        bus.publish(IduCarSignal.SPEED_KMH, 40f, IduCarSignalSource.OBD, atMillis = 3_500L)

        val reading = bus.snapshot.value[IduCarSignal.SPEED_KMH]
        assertEquals(40f, reading?.value)
        assertEquals(IduCarSignalSource.OBD, reading?.source)
        assertEquals(3_500L, reading?.atMillis)
        assertEquals(40f, bus.snapshot.value.fresh(IduCarSignal.SPEED_KMH, 8_000L)?.value)
        assertNull(bus.snapshot.value.fresh(IduCarSignal.SPEED_KMH, 8_501L))
    }

    @Test
    fun `want and unwant are refcounted and never negative`() {
        val bus = bus()
        assertTrue(bus.wanted.isEmpty())

        bus.want(IduCarSignal.SPEED_KMH)
        bus.want(IduCarSignal.SPEED_KMH)
        assertEquals(setOf(IduCarSignal.SPEED_KMH), bus.wanted)

        bus.unwant(IduCarSignal.SPEED_KMH)
        assertEquals(setOf(IduCarSignal.SPEED_KMH), bus.wanted)

        bus.unwant(IduCarSignal.SPEED_KMH)
        assertTrue(bus.wanted.isEmpty())

        bus.unwant(IduCarSignal.SPEED_KMH)
        assertTrue(bus.wanted.isEmpty())
    }

    @Test
    fun `NaN and negative values are rejected`() {
        val bus = bus()
        assertFalse(
            bus.publish(IduCarSignal.SPEED_KMH, Float.NaN, IduCarSignalSource.GPS, 1_000L),
        )
        assertFalse(
            bus.publish(IduCarSignal.SPEED_KMH, -1f, IduCarSignalSource.GPS, 1_000L),
        )
        assertFalse(
            bus.publish(IduCarSignal.RPM, -200f, IduCarSignalSource.OBD, 1_000L),
        )
        assertNull(bus.value(IduCarSignal.SPEED_KMH, 1_000L))
        assertNull(bus.value(IduCarSignal.RPM, 1_000L))
    }

    @Test
    fun `speed above 300 km per hour is rejected as implausible`() {
        val bus = bus()
        assertTrue(bus.publish(IduCarSignal.SPEED_KMH, 300f, IduCarSignalSource.GPS, 1_000L))
        assertEquals(300f, bus.value(IduCarSignal.SPEED_KMH, 1_000L))

        assertFalse(bus.publish(IduCarSignal.SPEED_KMH, 300.1f, IduCarSignalSource.CAR, 1_000L))
        assertEquals(IduCarSignalSource.GPS, bus.source(IduCarSignal.SPEED_KMH, 1_000L))
    }

    @Test
    fun `publishing null for an unknown source changes nothing`() {
        val bus = bus()
        bus.publish(IduCarSignal.SPEED_KMH, 20f, IduCarSignalSource.GPS, 1_000L)
        assertFalse(
            bus.publish(IduCarSignal.SPEED_KMH, null, IduCarSignalSource.OBD, 1_100L),
        )
        assertEquals(20f, bus.value(IduCarSignal.SPEED_KMH, 1_100L))
    }
}
