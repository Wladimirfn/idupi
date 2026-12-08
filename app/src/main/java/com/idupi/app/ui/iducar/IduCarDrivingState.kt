package com.idupi.app.ui.iducar

/**
 * Whether the car is parked or moving, as far as IDUCar can tell.
 *
 * T4b only surfaces it in the projected top bar; T4c will use it to gate the
 * Apps hub. No other behaviour depends on it yet.
 */
internal sealed interface IduCarDrivingState {
    data object Unknown : IduCarDrivingState
    data object Parked : IduCarDrivingState
    /** [speedKmh] is null when only the car's driving restrictions say it moves. */
    data class Moving(val speedKmh: Int?) : IduCarDrivingState
}

/** Gear positions normalized away from the car SDK's numeric constants. */
internal enum class IduCarGear {
    UNKNOWN,
    PARK,
    REVERSE,
    NEUTRAL,
    DRIVE,
    OTHER,
}

/**
 * Latest raw driving signals. Car sensors win over the phone GPS fallback;
 * null means "no reading yet" (not "zero").
 */
internal data class IduCarDrivingSignals(
    val parkingBrakeEngaged: Boolean? = null,
    val gear: IduCarGear = IduCarGear.UNKNOWN,
    val carSpeedKmh: Float? = null,
    val gpsSpeedKmh: Float? = null,
    /**
     * Android Auto DRIVING_STATUS bitmask (sensor 11): 0 = unrestricted, any
     * set bit = the car restricts the UI because it is moving. This is the
     * signal the DHU `restrict` command and real head units provide.
     */
    val driveRestrictions: Int? = null,
)

/**
 * Pure reducer for [IduCarDrivingSignals]. Kept free of Android types so it can
 * be covered by plain JVM tests.
 *
 * Rules, in order:
 * 1. Parking brake engaged or gear in Park means [IduCarDrivingState.Parked].
 * 2. Otherwise, a valid car speed above 5 km/h means [IduCarDrivingState.Moving].
 * 3. With no usable car speed, the phone GPS speed is used the same way.
 * 4. Without a usable speed, the car's DRIVING_STATUS decides: 0 means
 *    [IduCarDrivingState.Parked], any restriction bit means
 *    [IduCarDrivingState.Moving] with an unknown speed.
 * 5. Anything else is [IduCarDrivingState.Unknown].
 */
internal object DrivingStatePolicy {

    const val MOVING_THRESHOLD_KMH = 5f

    fun reduce(signals: IduCarDrivingSignals): IduCarDrivingState {
        if (signals.parkingBrakeEngaged == true) return IduCarDrivingState.Parked
        if (signals.gear == IduCarGear.PARK) return IduCarDrivingState.Parked

        val speedKmh = validSpeed(signals.carSpeedKmh) ?: validSpeed(signals.gpsSpeedKmh)
        if (speedKmh != null && speedKmh > MOVING_THRESHOLD_KMH) {
            return IduCarDrivingState.Moving(Math.round(speedKmh))
        }
        return when (val restrictions = signals.driveRestrictions) {
            null -> IduCarDrivingState.Unknown
            DRIVE_STATUS_UNRESTRICTED -> IduCarDrivingState.Parked
            else -> if (restrictions > 0) IduCarDrivingState.Moving(null) else IduCarDrivingState.Unknown
        }
    }

    /**
     * Whether the car itself forbids video right now (DRIVE_STATUS_NO_VIDEO
     * bit). Null when the car has not reported a driving status. T4c gates
     * video on this together with the owner's consent rule.
     */
    fun carForbidsVideo(signals: IduCarDrivingSignals): Boolean? =
        signals.driveRestrictions?.let { it > 0 && (it and DRIVE_STATUS_NO_VIDEO) != 0 }

    /** Mirrors CarSensorEvent.DrivingStatusData constants (kept SDK-free). */
    const val DRIVE_STATUS_UNRESTRICTED = 0
    const val DRIVE_STATUS_NO_VIDEO = 1

    private fun validSpeed(value: Float?): Float? =
        value?.takeIf { it.isFinite() && it >= 0f }
}
