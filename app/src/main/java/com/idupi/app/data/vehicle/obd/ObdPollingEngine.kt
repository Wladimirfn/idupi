package com.idupi.app.data.vehicle.obd

import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource
import kotlinx.coroutines.delay

/**
 * Polls only the signals some attached cockpit currently wants, publishes the
 * decoded values to every attached bus with source OBD, and clears OBD values
 * when the link is lost so the GPS fallback takes over again.
 *
 * Pure over [Elm327Session] + [ObdLink]; the repository adds Bluetooth, config
 * and retry around it. Tests drive it with a fake link and a real bus.
 */
internal class ObdPollingEngine(
    private val buses: () -> List<IduCarSignalBus>,
    private val session: Elm327Session,
    private val link: ObdLink,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    sealed interface Outcome {
        data object Ok : Outcome
        data class Lost(val failures: Int) : Outcome
    }

    private var lastSlowAtMillis = -SLOW_INTERVAL_MS
    private var consecutiveFailures = 0
    private var closed = false

    /**
     * One fast round of the wanted PIDs plus the slow PIDs when 2 s elapsed.
     * A failed query is retried through [Elm327Session.resync]; the fourth
     * consecutive failure declares the link lost.
     */
    suspend fun pollOnce(supported: Set<Int>, voltagePidSupported: Boolean): Outcome {
        if (closed) return Outcome.Lost(consecutiveFailures)
        val wanted = wantedSignals()
        if (wanted.isEmpty()) {
            sleep(IDLE_DELAY_MS)
            return Outcome.Ok
        }

        var failed = false
        for (signal in ObdPids.FAST_SIGNALS) {
            if (signal !in wanted) continue
            val pid = ObdPids.pidForSignal(signal) ?: continue
            if (pid !in supported) {
                publish(signal, null)
                continue
            }
            when (val result = session.readPid(pid)) {
                is Elm327Session.PidResult.Data -> publish(signal, ObdPids.decode(pid, result.bytes))
                Elm327Session.PidResult.NoData -> publish(signal, null)
                Elm327Session.PidResult.Failure -> failed = true
            }
        }

        val now = nowMillis()
        if (now - lastSlowAtMillis >= SLOW_INTERVAL_MS) {
            lastSlowAtMillis = now
            if (IduCarSignal.COOLANT_C in wanted && ObdPids.COOLANT in supported) {
                when (val result = session.readPid(ObdPids.COOLANT)) {
                    is Elm327Session.PidResult.Data ->
                        publish(IduCarSignal.COOLANT_C, ObdPids.decode(ObdPids.COOLANT, result.bytes))
                    Elm327Session.PidResult.NoData -> publish(IduCarSignal.COOLANT_C, null)
                    Elm327Session.PidResult.Failure -> failed = true
                }
            }
            if (IduCarSignal.VOLTAGE_V in wanted) {
                if (voltagePidSupported) {
                    when (val result = session.readPid(ObdPids.MODULE_VOLTAGE)) {
                        is Elm327Session.PidResult.Data ->
                            publish(
                                IduCarSignal.VOLTAGE_V,
                                ObdPids.decode(ObdPids.MODULE_VOLTAGE, result.bytes),
                            )
                        Elm327Session.PidResult.NoData -> publish(IduCarSignal.VOLTAGE_V, null)
                        Elm327Session.PidResult.Failure -> failed = true
                    }
                } else {
                    publish(IduCarSignal.VOLTAGE_V, session.batteryVolts())
                }
            }
        }

        if (failed) {
            consecutiveFailures++
            session.resync()
            if (consecutiveFailures > MAX_CONSECUTIVE_FAILURES) {
                disconnect()
                return Outcome.Lost(consecutiveFailures)
            }
        } else {
            consecutiveFailures = 0
        }

        sleep(ROUND_GAP_MS)
        return Outcome.Ok
    }

    /** Clears OBD values everywhere and closes the link; safe to call once. */
    fun disconnect() {
        closed = true
        runCatching { link.close() }
        buses().forEach { it.clear(IduCarSignalSource.OBD) }
    }

    private fun wantedSignals(): Set<IduCarSignal> =
        buses().flatMap { it.wanted }.toSet()

    private fun publish(signal: IduCarSignal, value: Float?) {
        val atMillis = nowMillis()
        buses().forEach { bus ->
            bus.publish(signal, value, IduCarSignalSource.OBD, atMillis)
        }
    }

    private companion object {
        const val ROUND_GAP_MS = 60L
        const val IDLE_DELAY_MS = 200L
        const val SLOW_INTERVAL_MS = 2_000L
        const val MAX_CONSECUTIVE_FAILURES = 3
    }
}
