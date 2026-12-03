package com.idupi.app.data.vehicle.obd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ObdPidsTest {

    @Test
    fun `speed is A km per hour`() {
        assertEquals(50f, ObdPids.decode(ObdPids.SPEED, listOf(0x32))!!)
        assertEquals(0f, ObdPids.decode(ObdPids.SPEED, listOf(0x00))!!)
    }

    @Test
    fun `rpm is 256A plus B over four`() {
        assertEquals(1726f, ObdPids.decode(ObdPids.RPM, listOf(0x1A, 0xF8))!!)
        assertEquals(0f, ObdPids.decode(ObdPids.RPM, listOf(0x00, 0x00))!!)
    }

    @Test
    fun `coolant is A minus forty`() {
        assertEquals(83f, ObdPids.decode(ObdPids.COOLANT, listOf(0x7B))!!)
        assertEquals(-40f, ObdPids.decode(ObdPids.COOLANT, listOf(0x00))!!)
    }

    @Test
    fun `throttle is A times one hundred over 255`() {
        assertEquals(100f, ObdPids.decode(ObdPids.THROTTLE, listOf(0xFF))!!)
        assertEquals(0f, ObdPids.decode(ObdPids.THROTTLE, listOf(0x00))!!)
        assertEquals(50.19608f, ObdPids.decode(ObdPids.THROTTLE, listOf(0x80))!!, 0.001f)
    }

    @Test
    fun `module voltage is 256A plus B over one thousand`() {
        assertEquals(12f, ObdPids.decode(ObdPids.MODULE_VOLTAGE, listOf(0x2E, 0xE0))!!)
        assertEquals(14.4f, ObdPids.decode(ObdPids.MODULE_VOLTAGE, listOf(0x38, 0x40))!!)
    }

    @Test
    fun `short or unknown data decodes to null`() {
        assertNull(ObdPids.decode(ObdPids.RPM, listOf(0x1A)))
        assertNull(ObdPids.decode(0x99, listOf(0x01)))
        assertNull(ObdPids.decode(ObdPids.SPEED, emptyList()))
    }

    @Test
    fun `pid commands and signal mapping are symmetric`() {
        assertEquals("010D", ObdPids.command(ObdPids.SPEED))
        assertEquals("0105", ObdPids.command(ObdPids.COOLANT))
        assertEquals("0142", ObdPids.command(ObdPids.MODULE_VOLTAGE))
        assertEquals(ObdPids.SPEED, ObdPids.pidForSignal(ObdPids.signalForPid(ObdPids.SPEED)!!))
        assertEquals(ObdPids.RPM, ObdPids.pidForSignal(ObdPids.signalForPid(ObdPids.RPM)!!))
    }
}
