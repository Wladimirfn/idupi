package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarCarHealthPolicyTest {

    @Test
    fun `coolant warns above 105 and is dangerous above 115`() {
        assertEquals(
            IduCarCarSeverity.OK,
            IduCarCarHealthPolicy.reduce(coolantC = 104f, voltageV = null, rpm = null, speedKmh = 0f).coolant,
        )
        assertEquals(
            IduCarCarSeverity.WARN,
            IduCarCarHealthPolicy.reduce(coolantC = 106f, voltageV = null, rpm = null, speedKmh = 0f).coolant,
        )
        assertEquals(
            IduCarCarSeverity.DANGER,
            IduCarCarHealthPolicy.reduce(coolantC = 116f, voltageV = null, rpm = null, speedKmh = 0f).coolant,
        )
    }

    @Test
    fun `battery uses 11 point 8 volts with the engine off`() {
        assertEquals(
            IduCarCarSeverity.WARN,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 11.7f, rpm = 0f, speedKmh = 0f).battery,
        )
        assertEquals(
            IduCarCarSeverity.OK,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 11.9f, rpm = 0f, speedKmh = 0f).battery,
        )
        assertEquals(
            IduCarCarSeverity.DANGER,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 10.9f, rpm = 0f, speedKmh = 0f).battery,
        )
    }

    @Test
    fun `battery uses 13 volts with the engine running`() {
        assertEquals(
            IduCarCarSeverity.WARN,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 12.9f, rpm = 800f, speedKmh = 0f).battery,
        )
        assertEquals(
            IduCarCarSeverity.OK,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 13.1f, rpm = 800f, speedKmh = 0f).battery,
        )
    }

    @Test
    fun `speed implies running when rpm is missing`() {
        assertEquals(
            IduCarCarSeverity.WARN,
            IduCarCarHealthPolicy.reduce(coolantC = null, voltageV = 12.9f, rpm = null, speedKmh = 30f).battery,
        )
    }

    @Test
    fun `MIL and tyre inputs drive engine and tyre zones`() {
        val health = IduCarCarHealthPolicy.reduce(
            coolantC = null,
            voltageV = null,
            rpm = null,
            speedKmh = 0f,
            milOn = true,
            tyreWarning = true,
        )
        assertEquals(IduCarCarSeverity.DANGER, health.engine)
        assertEquals(IduCarCarSeverity.WARN, health.tyres)
    }

    @Test
    fun `missing data is OK and severity lookup matches the zones`() {
        val health = IduCarCarHealthPolicy.reduce(null, null, null, null)
        assertEquals(IduCarCarSeverity.OK, health.worst)
        assertEquals(health.battery, health.severity(IduCarCarZone.BATTERY))
        assertEquals(health.engine, health.severity(IduCarCarZone.ENGINE))
    }
}
