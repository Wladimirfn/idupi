package com.idupi.app.data.vehicle.obd

import com.idupi.app.data.vehicle.IduCarSignal

/**
 * SAE J1979 mode 01 PIDs used by IDUCar A2.
 *
 * Decoding is pure and lives here so the session only moves bytes: speed `A`,
 * rpm `(256A+B)/4`, coolant `A-40`, throttle `A*100/255`, module voltage
 * `(256A+B)/1000`.
 */
object ObdPids {

    const val SPEED = 0x0D
    const val RPM = 0x0C
    const val COOLANT = 0x05
    const val THROTTLE = 0x11
    const val MODULE_VOLTAGE = 0x42

    /** Polled every round (60 ms gap). */
    val FAST_SIGNALS: List<IduCarSignal> = listOf(
        IduCarSignal.SPEED_KMH,
        IduCarSignal.RPM,
        IduCarSignal.THROTTLE_PCT,
    )

    /** Polled every 2 s. */
    val SLOW_SIGNALS: List<IduCarSignal> = listOf(
        IduCarSignal.COOLANT_C,
        IduCarSignal.VOLTAGE_V,
    )

    fun command(pid: Int): String = "01" + pid.toString(16).uppercase().padStart(2, '0')

    fun signalForPid(pid: Int): IduCarSignal? = when (pid) {
        SPEED -> IduCarSignal.SPEED_KMH
        RPM -> IduCarSignal.RPM
        COOLANT -> IduCarSignal.COOLANT_C
        THROTTLE -> IduCarSignal.THROTTLE_PCT
        MODULE_VOLTAGE -> IduCarSignal.VOLTAGE_V
        else -> null
    }

    fun pidForSignal(signal: IduCarSignal): Int? = when (signal) {
        IduCarSignal.SPEED_KMH -> SPEED
        IduCarSignal.RPM -> RPM
        IduCarSignal.COOLANT_C -> COOLANT
        IduCarSignal.THROTTLE_PCT -> THROTTLE
        IduCarSignal.VOLTAGE_V -> MODULE_VOLTAGE
    }

    /** Decodes the data bytes that follow the `41 <pid>` header. */
    fun decode(pid: Int, data: List<Int>): Float? {
        val a = data.getOrNull(0) ?: return null
        return when (pid) {
            SPEED -> a.toFloat()
            RPM -> {
                val b = data.getOrNull(1) ?: return null
                ((a * 256) + b) / 4f
            }
            COOLANT -> (a - 40).toFloat()
            THROTTLE -> a * 100f / 255f
            MODULE_VOLTAGE -> {
                val b = data.getOrNull(1) ?: return null
                ((a * 256) + b) / 1000f
            }
            else -> null
        }
    }
}
