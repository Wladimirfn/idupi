package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.IduCarThemeMode
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarThemePolicyTest {

    private val santiago = IduCarSolarLocation(latitude = -33.45, longitude = -70.67)
    private val tromso = IduCarSolarLocation(latitude = 69.65, longitude = 18.96)
    private val puertoMontt = IduCarSolarLocation(latitude = -41.47, longitude = -72.94)

    private fun local(zone: String, dateTime: String): ZonedDateTime =
        LocalDateTime.parse(dateTime).atZone(ZoneId.of(zone))

    private fun isNight(
        mode: IduCarThemeMode,
        carNight: Boolean? = null,
        location: IduCarSolarLocation? = null,
        zone: String = "America/Santiago",
        dateTime: String,
    ): Boolean = IduCarThemePolicy.isNight(mode, carNight, location, local(zone, dateTime))

    @Test
    fun `day mode is fixed`() {
        assertFalse(isNight(IduCarThemeMode.DAY, dateTime = "2026-06-21T23:30"))
    }

    @Test
    fun `night mode is fixed`() {
        assertTrue(isNight(IduCarThemeMode.NIGHT, dateTime = "2026-06-21T12:00"))
    }

    @Test
    fun `a car night signal turns night on but never off`() {
        assertTrue(isNight(IduCarThemeMode.AUTO, carNight = true, dateTime = "2026-06-21T12:00"))
        // R9g: the DHU (and a real car with the headlights off) reports false
        // all night; sunset still has to turn the theme to night.
        assertTrue(
            isNight(
                IduCarThemeMode.AUTO,
                carNight = false,
                location = santiago,
                dateTime = "2026-06-21T23:30",
            ),
        )
    }

    @Test
    fun `DHU car night false at 2343 in Puerto Montt is night`() {
        // The owner's 2.36 report: 23:43, AUTO stayed light on the DHU.
        assertTrue(
            isNight(
                IduCarThemeMode.AUTO,
                carNight = false,
                location = puertoMontt,
                dateTime = "2026-12-04T23:43",
            ),
        )
    }

    @Test
    fun `car night true at noon is night`() {
        assertTrue(
            isNight(
                IduCarThemeMode.AUTO,
                carNight = true,
                location = santiago,
                dateTime = "2026-12-04T12:00",
            ),
        )
    }

    @Test
    fun `car night false at noon is day`() {
        assertFalse(
            isNight(
                IduCarThemeMode.AUTO,
                carNight = false,
                location = santiago,
                dateTime = "2026-12-04T12:00",
            ),
        )
    }

    @Test
    fun `car night false without a location falls back to the time rule`() {
        assertTrue(
            isNight(
                IduCarThemeMode.AUTO,
                carNight = false,
                dateTime = "2026-12-04T23:43",
            ),
        )
    }

    @Test
    fun `auto without car or location uses the 19 to 7 rule`() {
        assertTrue(isNight(IduCarThemeMode.AUTO, dateTime = "2026-06-21T06:59"))
        assertFalse(isNight(IduCarThemeMode.AUTO, dateTime = "2026-06-21T07:00"))
        assertFalse(isNight(IduCarThemeMode.AUTO, dateTime = "2026-06-21T18:59"))
        assertTrue(isNight(IduCarThemeMode.AUTO, dateTime = "2026-06-21T19:00"))
    }

    @Test
    fun `santiago winter follows sunrise and sunset`() {
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-06-21T06:00"),
        )
        assertFalse(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-06-21T12:00"),
        )
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-06-21T20:00"),
        )
    }

    @Test
    fun `santiago summer follows sunrise and sunset`() {
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-12-21T05:00"),
        )
        assertFalse(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-12-21T12:00"),
        )
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-12-21T23:00"),
        )
    }

    @Test
    fun `solar window overrides the fixed time rule`() {
        // Summer sunset in Santiago is near 20:50, so 19:30 is still day even
        // though the 19:00 time rule would call it night.
        assertFalse(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-12-21T19:30"),
        )
        // Winter sunrise is near 07:50, so 07:30 is still night even though
        // the 07:00 time rule would call it day.
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = santiago, dateTime = "2026-06-21T07:30"),
        )
    }

    @Test
    fun `polar night and midnight sun are handled`() {
        assertTrue(
            isNight(
                IduCarThemeMode.AUTO,
                location = tromso,
                zone = "Europe/Oslo",
                dateTime = "2026-12-21T12:00",
            ),
        )
        assertFalse(
            isNight(
                IduCarThemeMode.AUTO,
                location = tromso,
                zone = "Europe/Oslo",
                dateTime = "2026-06-21T23:30",
            ),
        )
    }

    @Test
    fun `invalid location falls back to the time rule`() {
        val invalid = IduCarSolarLocation(Double.NaN, 200.0)
        assertFalse(
            isNight(IduCarThemeMode.AUTO, location = invalid, dateTime = "2026-06-21T12:00"),
        )
        assertTrue(
            isNight(IduCarThemeMode.AUTO, location = invalid, dateTime = "2026-06-21T20:00"),
        )
    }
}
