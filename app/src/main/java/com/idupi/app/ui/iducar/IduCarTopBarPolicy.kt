package com.idupi.app.ui.iducar

import com.idupi.app.data.phone.SignalMapping
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Current weather at the last known location, as returned by Open-Meteo. */
internal data class IduCarWeather(
    val temperatureC: Double,
    val windSpeedKmh: Double,
)

/** Resolved state of the now-playing section of the top bar. */
internal data class IduCarNowPlaying(
    val label: String,
    val controlsEnabled: Boolean,
    val playing: Boolean,
)

/**
 * Pure rules for the R3 top bar pill: the Open-Meteo response, its Spanish
 * formatting, which slots stay visible, the "Sin reproducción" fallback and
 * the battery/signal readouts. Android glue lives in IduCarWeatherClient.
 */
internal object IduCarWeatherPolicy {

    const val REFRESH_MILLIS = 15 * 60 * 1000L

    private const val ENDPOINT = "https://api.open-meteo.com/v1/forecast"

    fun requestUrl(location: IduCarSolarLocation): String = buildString {
        append(ENDPOINT)
        append("?latitude=")
        append(String.format(Locale.US, "%.4f", location.latitude))
        append("&longitude=")
        append(String.format(Locale.US, "%.4f", location.longitude))
        append("&current=temperature_2m,wind_speed_10m")
    }

    /**
     * Reads `current.temperature_2m` and `current.wind_speed_10m` from the
     * Open-Meteo payload. A missing field, a malformed body or an error object
     * returns null so the pill hides the weather slot instead of guessing.
     */
    fun parse(raw: String): IduCarWeather? = runCatching {
        val current = Json.parseToJsonElement(raw).jsonObject["current"]?.jsonObject
            ?: return null
        val temperature = current["temperature_2m"]?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: return null
        val wind = current["wind_speed_10m"]?.jsonPrimitive?.content?.toDoubleOrNull()
            ?: return null
        if (!temperature.isFinite() || !wind.isFinite()) return null
        IduCarWeather(temperatureC = temperature, windSpeedKmh = wind)
    }.getOrNull()

    fun formatTemperature(celsius: Double): String = "${celsius.roundToInt()} °C"

    fun formatWind(kmh: Double): String = "${kmh.roundToInt()} km/h"

    /** One line for the pill; compact keeps the same words but a shorter font. */
    fun formatSummary(weather: IduCarWeather): String =
        "${formatTemperature(weather.temperatureC)} · ${formatWind(weather.windSpeedKmh)}"
}

internal object IduCarTopBarSlotPolicy {

    const val NO_MEDIA_LABEL = "Sin reproducción"
    private const val MEDIA_WITHOUT_TITLE_LABEL = "Reproducción web"

    /**
     * Hides the weather slot when there is no valid location, the request has
     * not produced a reading yet or the phone has no network.
     */
    fun weatherVisible(
        location: IduCarSolarLocation?,
        weather: IduCarWeather?,
        online: Boolean,
    ): Boolean = location?.isValid == true && weather != null

    /**
     * How long the pill keeps the last track after the page stops reporting
     * media. Pages report "no media" for a moment while buffering or changing
     * track; without a hold the transport buttons blink off and on.
     */
    const val NO_MEDIA_HOLD_MILLIS = 4_000L

    /**
     * The page media state owns the pill while it reports media. A paused page
     * keeps its title and enabled controls; without media the label falls back
     * to "Sin reproducción" and the transport buttons are disabled.
     */
    fun nowPlaying(state: WebMediaState): IduCarNowPlaying {
        val title = state.title.trim()
        val label = when {
            !state.hasMedia -> NO_MEDIA_LABEL
            title.isNotEmpty() -> title
            else -> MEDIA_WITHOUT_TITLE_LABEL
        }
        return IduCarNowPlaying(
            label = label,
            controlsEnabled = state.hasMedia,
            playing = state.hasMedia && state.playing,
        )
    }

    /** 0..4 filled signal bars; an unreadable level renders all bars empty. */
    fun signalBars(level: Int?): Int = level?.let(SignalMapping::clampLevel) ?: 0

    fun batteryLabel(percent: Int?): String = percent?.let { "$it%" } ?: "—"

    fun batteryLow(percent: Int?): Boolean = percent != null && percent <= 20
}
