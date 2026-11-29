package com.idupi.app.data.xiaomi.miio

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * URN mapping on the real released specs saved under `src/test/resources/miot`:
 * the owner's purifier (`zhimi.airp.mb5`), a light, a plug and an air
 * conditioner for `target-temperature`.
 */
class MiotMapperTest {

    private fun fixture(name: String): MiotInstanceDoc =
        MiotSpecJson.decode(
            requireNotNull(javaClass.getResourceAsStream("/miot/$name.json")) {
                "missing fixture $name"
            }.readBytes().decodeToString(),
        )

    @Test
    fun `the purifier exposes power mode fan and its sensors`() {
        val device = MiotMapper.map(fixture("zhimi-airp-mb5"))

        assertEquals(MiotDeviceClass.AIR_PURIFIER, device.deviceClass)
        assertEquals("Air Purifier", device.description)

        val power = requireNotNull(device.control(MiotControlKind.POWER))
        assertEquals(2, power.siid)
        assertEquals(1, power.piid)
        assertEquals("bool", power.format)
        assertTrue(power.writable)

        val mode = requireNotNull(device.control(MiotControlKind.MODE))
        assertEquals(listOf(0L, 1L, 2L, 3L), mode.options.map { it.value })
        assertEquals(
            listOf("Automático", "Dormir", "Favorito", "Manual"),
            mode.options.map { it.label },
        )

        val fan = requireNotNull(device.control(MiotControlKind.FAN_LEVEL))
        assertEquals(listOf(1L, 2L, 3L), fan.options.map { it.value })
        assertEquals(listOf("Nivel 1", "Nivel 2", "Nivel 3"), fan.options.map { it.label })

        val sensors = device.sensors.map { it.kind }.toSet()
        assertTrue(sensors.containsAll(
            setOf(
                MiotControlKind.TEMPERATURE,
                MiotControlKind.HUMIDITY,
                MiotControlKind.PM25,
                MiotControlKind.FILTER_LIFE,
            ),
        ))
        val humidity = requireNotNull(device.control(MiotControlKind.HUMIDITY))
        assertFalse(humidity.writable)
        assertEquals("%", MiotValues.unitLabel(humidity.unit))

        val actions = device.actions.map { it.slug }.toSet()
        assertTrue(actions.containsAll(setOf("toggle", "reset-filter-life")))

        // Vendor namespace properties are optional extras, never controls.
        assertTrue(device.extras.any { it.slug == "moto-speed-rpm" })
        assertFalse(device.controls.any { it.slug == "moto-speed-rpm" })
    }

    @Test
    fun `the light exposes brightness and color temperature ranges`() {
        val device = MiotMapper.map(fixture("yeelink-lamp4"))

        assertEquals(MiotDeviceClass.LIGHT, device.deviceClass)
        val brightness = requireNotNull(device.control(MiotControlKind.BRIGHTNESS))
        assertEquals(2, brightness.siid)
        assertEquals(2, brightness.piid)
        assertTrue(brightness.writable)
        assertEquals(1.0, requireNotNull(brightness.range).min, 0.0001)
        assertEquals(100.0, requireNotNull(brightness.range).max, 0.0001)

        val temperature = requireNotNull(device.control(MiotControlKind.COLOR_TEMPERATURE))
        assertEquals(2600.0, requireNotNull(temperature.range).min, 0.0001)
        assertEquals(5000.0, requireNotNull(temperature.range).max, 0.0001)

        val mode = requireNotNull(device.control(MiotControlKind.MODE))
        assertEquals(7, mode.options.size)
        assertEquals("Lectura", mode.options.first().label)
        assertFalse("value-list labels from the device are never invented", mode.options.any {
            it.label.isBlank()
        })
        assertTrue(device.actions.any { it.slug == "toggle" })
    }

    @Test
    fun `the plug only has power`() {
        val device = MiotMapper.map(fixture("cuco-plug-cp1"))

        assertEquals(MiotDeviceClass.OUTLET, device.deviceClass)
        assertNotNull(device.control(MiotControlKind.POWER))
        assertEquals(1, device.writableControls.size)
        assertTrue(device.sensors.isEmpty())
        assertTrue(device.actions.isEmpty())
    }

    @Test
    fun `an air conditioner maps target temperature`() {
        val device = MiotMapper.map(fixture("zhimi-aircondition-za2"))

        assertEquals(MiotDeviceClass.AIR_CONDITIONER, device.deviceClass)
        val target = requireNotNull(device.control(MiotControlKind.TARGET_TEMPERATURE))
        assertEquals(2, target.siid)
        assertEquals(3, target.piid)
        assertEquals(16.0, requireNotNull(target.range).min, 0.0001)
        assertEquals(32.0, requireNotNull(target.range).max, 0.0001)
        assertEquals("°C", MiotValues.unitValue(target))
        assertTrue(target.options.isEmpty())
    }

    @Test
    fun `power parses on off and booleans`() {
        val power = requireNotNull(
            MiotMapper.map(fixture("zhimi-airp-mb5")).control(MiotControlKind.POWER),
        )
        assertEquals("true", MiotValues.parse(power, "on")?.toString())
        assertEquals("true", MiotValues.parse(power, "encendido")?.toString())
        assertEquals("false", MiotValues.parse(power, "off")?.toString())
        assertEquals("false", MiotValues.parse(power, "apagado")?.toString())
        assertNull(MiotValues.parse(power, "tal vez"))
    }

    @Test
    fun `mode parses a value from the value list by number or label`() {
        val mode = requireNotNull(
            MiotMapper.map(fixture("zhimi-airp-mb5")).control(MiotControlKind.MODE),
        )
        assertEquals("1", MiotValues.parse(mode, "1")?.toString())
        assertEquals("1", MiotValues.parse(mode, "sleep")?.toString())
        assertEquals("1", MiotValues.parse(mode, "Dormir")?.toString())
        assertNull(MiotValues.parse(mode, "9"))
        assertNull(MiotValues.parse(mode, "turbo"))
    }

    @Test
    fun `a range value must be inside the range`() {
        val target = requireNotNull(
            MiotMapper.map(fixture("zhimi-aircondition-za2"))
                .control(MiotControlKind.TARGET_TEMPERATURE),
        )
        assertEquals("24", MiotValues.parse(target, "24")?.toString())
        assertNull(MiotValues.parse(target, "40"))
        assertNull(MiotValues.parse(target, "15"))
        assertNull(MiotValues.parse(target, "frío"))
    }

    @Test
    fun `a slider value snaps to the spec step`() {
        val target = requireNotNull(
            MiotMapper.map(fixture("zhimi-aircondition-za2"))
                .control(MiotControlKind.TARGET_TEMPERATURE),
        )
        assertEquals("24", MiotValues.forRange(target, 23.6)?.toString())
        assertEquals("25", MiotValues.forRange(target, 24.7)?.toString())
        assertNull(MiotValues.forRange(target, 40.0))
    }

    @Test
    fun `sensor text carries the unit`() {
        val device = MiotMapper.map(fixture("zhimi-airp-mb5"))
        val temperature = requireNotNull(device.control(MiotControlKind.TEMPERATURE))
        assertEquals("21.4 °C", MiotValues.display(temperature, JsonPrimitive(21.4)))
        val pm25 = requireNotNull(device.control(MiotControlKind.PM25))
        assertEquals("12 µg/m³", MiotValues.display(pm25, JsonPrimitive(12)))
        assertEquals("Encendido", MiotValues.display(
            requireNotNull(device.control(MiotControlKind.POWER)),
            JsonPrimitive(true),
        ))
    }

    @Test
    fun `the control key is stable for the devices command`() {
        val device = MiotMapper.map(fixture("zhimi-airp-mb5"))
        assertEquals("power", requireNotNull(device.control(MiotControlKind.POWER)).key)
        assertEquals("fan_level", requireNotNull(device.control(MiotControlKind.FAN_LEVEL)).key)
        assertEquals(
            "action:reset-filter-life",
            requireNotNull(device.action("reset-filter-life")).key,
        )
        assertEquals("2.1", requireNotNull(device.control(MiotControlKind.POWER)).propertyKey)
    }
}
