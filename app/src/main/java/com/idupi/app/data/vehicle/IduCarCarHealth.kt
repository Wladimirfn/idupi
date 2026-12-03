package com.idupi.app.data.vehicle

/** Zones highlighted on the car stage. */
enum class IduCarCarZone {
    ENGINE,
    BATTERY,
    COOLANT,
    TYRES,
}

enum class IduCarCarSeverity {
    OK,
    WARN,
    DANGER,
}

/** One immutable health snapshot for the car stage and the status chips. */
data class IduCarCarHealth(
    val engine: IduCarCarSeverity = IduCarCarSeverity.OK,
    val battery: IduCarCarSeverity = IduCarCarSeverity.OK,
    val coolant: IduCarCarSeverity = IduCarCarSeverity.OK,
    val tyres: IduCarCarSeverity = IduCarCarSeverity.OK,
) {
    fun severity(zone: IduCarCarZone): IduCarCarSeverity = when (zone) {
        IduCarCarZone.ENGINE -> engine
        IduCarCarZone.BATTERY -> battery
        IduCarCarZone.COOLANT -> coolant
        IduCarCarZone.TYRES -> tyres
    }

    val worst: IduCarCarSeverity
        get() = listOf(engine, battery, coolant, tyres).maxBy { it.ordinal }

    val hasWarning: Boolean
        get() = worst != IduCarCarSeverity.OK
}

/**
 * Pure reducer from bus values and alert inputs (A3). Thresholds follow the
 * owner spec: coolant warns at 105 °C and is dangerous at 115 °C; the battery
 * warns below 11.8 V with the engine off or below 13.0 V running, and is
 * dangerous below 11.0 V. MIL/DTC and TPMS inputs stay false until A4.
 */
object IduCarCarHealthPolicy {

    const val COOLANT_WARN_C = 105f
    const val COOLANT_DANGER_C = 115f

    const val BATTERY_WARN_ENGINE_OFF_V = 11.8f
    const val BATTERY_WARN_RUNNING_V = 13.0f
    const val BATTERY_DANGER_V = 11.0f

    /** Below this speed with no RPM we treat the engine as off. */
    const val RUNNING_SPEED_KMH = 5f

    fun reduce(
        coolantC: Float?,
        voltageV: Float?,
        rpm: Float?,
        speedKmh: Float?,
        milOn: Boolean = false,
        tyreWarning: Boolean = false,
    ): IduCarCarHealth {
        val running = (rpm ?: 0f) > 0f || (speedKmh ?: 0f) > RUNNING_SPEED_KMH
        return IduCarCarHealth(
            engine = if (milOn) IduCarCarSeverity.DANGER else IduCarCarSeverity.OK,
            battery = batterySeverity(voltageV, running),
            coolant = coolantSeverity(coolantC),
            tyres = if (tyreWarning) IduCarCarSeverity.WARN else IduCarCarSeverity.OK,
        )
    }

    private fun coolantSeverity(coolantC: Float?): IduCarCarSeverity = when {
        coolantC == null -> IduCarCarSeverity.OK
        coolantC > COOLANT_DANGER_C -> IduCarCarSeverity.DANGER
        coolantC > COOLANT_WARN_C -> IduCarCarSeverity.WARN
        else -> IduCarCarSeverity.OK
    }

    private fun batterySeverity(voltageV: Float?, running: Boolean): IduCarCarSeverity {
        if (voltageV == null) return IduCarCarSeverity.OK
        val warnBelow = if (running) BATTERY_WARN_RUNNING_V else BATTERY_WARN_ENGINE_OFF_V
        return when {
            voltageV < BATTERY_DANGER_V -> IduCarCarSeverity.DANGER
            voltageV < warnBelow -> IduCarCarSeverity.WARN
            else -> IduCarCarSeverity.OK
        }
    }
}
