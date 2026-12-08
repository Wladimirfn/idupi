package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.IduCarThemeMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.tan

/** Last known latitude/longitude used only for the AUTO sunrise/sunset rule. */
internal data class IduCarSolarLocation(
    val latitude: Double,
    val longitude: Double,
) {
    val isValid: Boolean
        get() = latitude.isFinite() && longitude.isFinite() &&
            latitude in -90.0..90.0 && longitude in -180.0..180.0
}

/**
 * Pure resolution of the persisted theme mode into "is it night right now".
 *
 * AUTO (R9g): the car's NIGHT signal can only turn night ON, never off; a DHU
 * or a car with the headlights off reports false all night. Otherwise the
 * sunrise/sunset at the last known location decides, and the 19:00-07:00
 * local time rule is the fallback when there is no location yet. DAY/NIGHT are
 * fixed.
 */
internal object IduCarThemePolicy {

    private const val NIGHT_START_HOUR = 19
    private const val NIGHT_END_HOUR = 7
    private const val ZENITH_DEGREES = 90.833

    fun isNight(
        mode: IduCarThemeMode,
        carNight: Boolean?,
        location: IduCarSolarLocation?,
        now: ZonedDateTime,
    ): Boolean = when (mode) {
        IduCarThemeMode.DAY -> false
        IduCarThemeMode.NIGHT -> true
        IduCarThemeMode.AUTO -> carNight == true ||
            (solarNight(location, now) ?: timeRuleNight(now))
    }

    private fun timeRuleNight(now: ZonedDateTime): Boolean =
        now.hour < NIGHT_END_HOUR || now.hour >= NIGHT_START_HOUR

    private fun solarNight(location: IduCarSolarLocation?, now: ZonedDateTime): Boolean? {
        val valid = location?.takeIf { it.isValid } ?: return null

        // NOAA solar calculation. The fractional year is evaluated at noon so
        // the window is stable through the day instead of drifting slightly.
        val gamma = 2.0 * PI / 365.0 * (now.dayOfYear - 1 + 0.5)
        val eqTimeMinutes = 229.18 * (
            0.000075 +
                0.001868 * cos(gamma) -
                0.032077 * sin(gamma) -
                0.014615 * cos(2 * gamma) -
                0.040849 * sin(2 * gamma)
            )
        val declination = 0.006918 -
            0.399912 * cos(gamma) +
            0.070257 * sin(gamma) -
            0.006758 * cos(2 * gamma) +
            0.000907 * sin(2 * gamma) -
            0.002697 * cos(3 * gamma) +
            0.00148 * sin(3 * gamma)

        val latitudeRad = Math.toRadians(valid.latitude)
        val cosHourAngle =
            cos(Math.toRadians(ZENITH_DEGREES)) / (cos(latitudeRad) * cos(declination)) -
                tan(latitudeRad) * tan(declination)

        if (cosHourAngle < -1.0) return false // polar day: the sun never sets
        if (cosHourAngle > 1.0) return true // polar night: the sun never rises

        val hourAngleDegrees = Math.toDegrees(acos(cosHourAngle))
        val solarNoonUtcMinutes = 720.0 - 4.0 * valid.longitude - eqTimeMinutes
        val sunrise = utcInstant(now.toLocalDate(), solarNoonUtcMinutes - 4.0 * hourAngleDegrees)
        val sunset = utcInstant(now.toLocalDate(), solarNoonUtcMinutes + 4.0 * hourAngleDegrees)

        val instant = now.toInstant()
        return instant.isBefore(sunrise) || !instant.isBefore(sunset)
    }

    private fun utcInstant(date: LocalDate, minutesFromUtcMidnight: Double): Instant =
        date.atStartOfDay(ZoneOffset.UTC)
            .plusSeconds((minutesFromUtcMidnight * 60.0).roundToLong())
            .toInstant()
}
