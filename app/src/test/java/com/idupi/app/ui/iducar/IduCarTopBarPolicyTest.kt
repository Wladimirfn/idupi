package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarTopBarPolicyTest {

    private val location = IduCarSolarLocation(latitude = -33.4489, longitude = -70.6693)

    // --- Open-Meteo -----------------------------------------------------

    @Test
    fun `parses the current temperature and wind from an Open-Meteo payload`() {
        val raw = """
            {
              "latitude": -33.5,
              "longitude": -70.75,
              "current_units": {"temperature_2m": "°C", "wind_speed_10m": "km/h"},
              "current": {"time": "2026-12-03T18:30", "interval": 900,
                          "temperature_2m": 21.4, "wind_speed_10m": 12.3}
            }
        """.trimIndent()

        val weather = IduCarWeatherPolicy.parse(raw)

        assertEquals(21.4, weather!!.temperatureC, 0.0001)
        assertEquals(12.3, weather.windSpeedKmh, 0.0001)
    }

    @Test
    fun `missing current block yields no weather`() {
        assertNull(IduCarWeatherPolicy.parse("""{"latitude": -33.5}"""))
    }

    @Test
    fun `missing wind yields no weather`() {
        val raw = """{"current": {"temperature_2m": 21.4}}"""
        assertNull(IduCarWeatherPolicy.parse(raw))
    }

    @Test
    fun `malformed or non-json bodies yield no weather`() {
        assertNull(IduCarWeatherPolicy.parse("not json"))
        assertNull(IduCarWeatherPolicy.parse(""))
        assertNull(IduCarWeatherPolicy.parse("""{"error": true, "reason": "bad request"}"""))
    }

    @Test
    fun `request url uses US decimals and the two current fields`() {
        val url = IduCarWeatherPolicy.requestUrl(location)

        assertTrue(url.startsWith("https://api.open-meteo.com/v1/forecast?latitude=-33.4489&longitude=-70.6693"))
        assertTrue(url.endsWith("&current=temperature_2m,wind_speed_10m"))
        assertFalse(url.contains("latitude=-33,4489"))
    }

    @Test
    fun `weather refreshes every fifteen minutes`() {
        assertEquals(15L * 60L * 1000L, IduCarWeatherPolicy.REFRESH_MILLIS)
    }

    @Test
    fun `formats temperature and wind for the pill`() {
        assertEquals("21 °C", IduCarWeatherPolicy.formatTemperature(21.4))
        assertEquals("22 °C", IduCarWeatherPolicy.formatTemperature(21.5))
        assertEquals("-3 °C", IduCarWeatherPolicy.formatTemperature(-2.6))
        assertEquals("12 km/h", IduCarWeatherPolicy.formatWind(12.3))
        assertEquals("0 km/h", IduCarWeatherPolicy.formatWind(0.0))
        assertEquals("21 °C · 12 km/h", IduCarWeatherPolicy.formatSummary(IduCarWeather(21.4, 12.3)))
    }

    // --- Slot visibility ------------------------------------------------

    @Test
    fun `weather slot needs a valid location, a reading and network`() {
        val weather = IduCarWeather(21.4, 12.3)

        assertTrue(IduCarTopBarSlotPolicy.weatherVisible(location, weather, online = true))
        assertFalse(IduCarTopBarSlotPolicy.weatherVisible(null, weather, online = true))
        assertFalse(IduCarTopBarSlotPolicy.weatherVisible(location, null, online = true))
        // The last reading stays visible through short network drops.
        assertTrue(IduCarTopBarSlotPolicy.weatherVisible(location, weather, online = false))
    }

    @Test
    fun `invalid coordinates hide the weather slot`() {
        val weather = IduCarWeather(21.4, 12.3)
        val invalid = IduCarSolarLocation(latitude = 123.0, longitude = 0.0)

        assertFalse(IduCarTopBarSlotPolicy.weatherVisible(invalid, weather, online = true))
    }

    // --- Now playing ----------------------------------------------------

    @Test
    fun `now playing exposes the page title and enables the controls`() {
        val state = WebMediaState(hasMedia = true, playing = true, title = "  Bohemian Rhapsody  ")

        val nowPlaying = IduCarTopBarSlotPolicy.nowPlaying(state)

        assertEquals("Bohemian Rhapsody", nowPlaying.label)
        assertTrue(nowPlaying.controlsEnabled)
        assertTrue(nowPlaying.playing)
    }

    @Test
    fun `paused media keeps the title and the controls enabled`() {
        val state = WebMediaState(hasMedia = true, playing = false, title = "Lofi")

        val nowPlaying = IduCarTopBarSlotPolicy.nowPlaying(state)

        assertEquals("Lofi", nowPlaying.label)
        assertTrue(nowPlaying.controlsEnabled)
        assertFalse(nowPlaying.playing)
    }

    @Test
    fun `idle page shows Sin reproduccion with disabled controls`() {
        val nowPlaying = IduCarTopBarSlotPolicy.nowPlaying(WebMediaState())

        assertEquals("Sin reproducción", nowPlaying.label)
        assertFalse(nowPlaying.controlsEnabled)
        assertFalse(nowPlaying.playing)
    }

    @Test
    fun `hasMedia without a title keeps the controls enabled`() {
        val nowPlaying = IduCarTopBarSlotPolicy.nowPlaying(
            WebMediaState(hasMedia = true, playing = true, title = "   "),
        )

        assertEquals("Reproducción web", nowPlaying.label)
        assertTrue(nowPlaying.controlsEnabled)
    }

    // --- Battery and signal ---------------------------------------------

    @Test
    fun `signal bars clamp levels into the four-bar range`() {
        assertEquals(4, IduCarTopBarSlotPolicy.signalBars(5))
        assertEquals(4, IduCarTopBarSlotPolicy.signalBars(4))
        assertEquals(2, IduCarTopBarSlotPolicy.signalBars(2))
        assertEquals(0, IduCarTopBarSlotPolicy.signalBars(-1))
        assertEquals(0, IduCarTopBarSlotPolicy.signalBars(null))
    }

    @Test
    fun `battery label keeps the percentage and marks an unknown reading`() {
        assertEquals("82%", IduCarTopBarSlotPolicy.batteryLabel(82))
        assertEquals("—", IduCarTopBarSlotPolicy.batteryLabel(null))
        assertTrue(IduCarTopBarSlotPolicy.batteryLow(20))
        assertTrue(IduCarTopBarSlotPolicy.batteryLow(5))
        assertFalse(IduCarTopBarSlotPolicy.batteryLow(21))
        assertFalse(IduCarTopBarSlotPolicy.batteryLow(null))
    }
}
