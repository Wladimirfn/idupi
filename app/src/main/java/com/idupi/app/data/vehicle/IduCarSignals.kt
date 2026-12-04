package com.idupi.app.data.vehicle

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Vehicle signals shown by IDUCar. Only [SPEED_KMH] is fed today (GPS and car
 * sensors); the rest are ready for the OBD2 layer (A2).
 */
enum class IduCarSignal {
    SPEED_KMH,
    RPM,
    COOLANT_C,
    VOLTAGE_V,
    THROTTLE_PCT,
}

/**
 * Where a reading comes from. A higher [priority] wins when more than one
 * source reports the same signal: the car's own sensors override the OBD
 * dongle, and both override the phone GPS fallback.
 */
enum class IduCarSignalSource(val priority: Int) {
    GPS(1),
    OBD(2),
    CAR(3),
}

/** One reading with the moment it was published. */
data class IduCarSignalReading(
    val signal: IduCarSignal,
    val value: Float,
    val source: IduCarSignalSource,
    val atMillis: Long,
) {
    fun isFresh(nowMillis: Long): Boolean =
        nowMillis - atMillis <= IduCarSignalBus.STALENESS_MS
}

/**
 * Immutable snapshot of the best reading per signal. It keeps the timestamp so
 * the UI can decide freshness itself (a source that stops publishing must turn
 * into "no data" even when no other signal changes).
 */
data class IduCarSignalsSnapshot(
    val readings: Map<IduCarSignal, IduCarSignalReading> = emptyMap(),
) {
    operator fun get(signal: IduCarSignal): IduCarSignalReading? = readings[signal]

    fun fresh(signal: IduCarSignal, nowMillis: Long): IduCarSignalReading? =
        readings[signal]?.takeIf { it.isFresh(nowMillis) }
}

/**
 * Priority bus for vehicle signals.
 *
 * Pure Kotlin: every read takes the current time, so tests never depend on the
 * wall clock. Publishing `null` removes only that source, letting a lower
 * priority source take over again. Values older than [STALENESS_MS] are ignored
 * by [value]/[source]/[reading].
 *
 * [want]/[unwant] are a refcounted demand registry (never negative) used by the
 * OBD poller in A2 to ask only for the signals the cockpit is showing.
 */
class IduCarSignalBus(
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val samples = mutableMapOf<IduCarSignal, MutableMap<IduCarSignalSource, IduCarSignalReading>>()
    private val wantedCounts = mutableMapOf<IduCarSignal, Int>()

    private val _snapshot = MutableStateFlow(IduCarSignalsSnapshot())
    val snapshot: StateFlow<IduCarSignalsSnapshot> = _snapshot.asStateFlow()

    val wanted: Set<IduCarSignal>
        get() = wantedCounts.filterValues { it > 0 }.keys.toSet()

    /**
     * Publishes [value] for [signal] from [source]. A null value removes only
     * that source. Returns false when the value is implausible and was ignored.
     */
    fun publish(
        signal: IduCarSignal,
        value: Float?,
        source: IduCarSignalSource,
        atMillis: Long,
    ): Boolean {
        if (value == null) {
            val removed = samples[signal]?.remove(source) != null
            if (removed) publishSnapshot()
            return removed
        }
        if (!isPlausible(signal, value)) return false
        samples.getOrPut(signal) { mutableMapOf() }[source] =
            IduCarSignalReading(signal, value, source, atMillis)
        publishSnapshot()
        return true
    }

    /** Best fresh value, or null when every source is missing or stale. */
    fun value(signal: IduCarSignal, nowMillis: Long = clock()): Float? =
        reading(signal, nowMillis)?.value

    /** Source that currently wins [signal], or null when there is no fresh data. */
    fun source(signal: IduCarSignal, nowMillis: Long = clock()): IduCarSignalSource? =
        reading(signal, nowMillis)?.source

    /** Best fresh reading (highest source priority) for [signal]. */
    fun reading(signal: IduCarSignal, nowMillis: Long = clock()): IduCarSignalReading? {
        val perSource = samples[signal] ?: return null
        return perSource.values
            .asSequence()
            .filter { it.isFresh(nowMillis) }
            .maxByOrNull { it.source.priority }
    }

    /** Removes every sample from [source]; other sources keep their readings. */
    fun clear(source: IduCarSignalSource) {
        var changed = false
        samples.values.forEach { perSource ->
            changed = perSource.remove(source) != null || changed
        }
        if (changed) publishSnapshot()
    }

    fun want(signal: IduCarSignal) {
        wantedCounts[signal] = (wantedCounts[signal] ?: 0) + 1
    }

    fun unwant(signal: IduCarSignal) {
        val count = wantedCounts[signal] ?: return
        if (count <= 1) {
            wantedCounts.remove(signal)
        } else {
            wantedCounts[signal] = count - 1
        }
    }

    private fun publishSnapshot() {
        val now = clock()
        val readings = buildMap {
            samples.forEach { (signal, perSource) ->
                // A stale high-priority reading (an OBD session that ended) must
                // not hide a live lower-priority one (phone GPS): pick the best
                // fresh reading, and only fall back to the newest when none is.
                val fresh = perSource.values.filter { it.isFresh(now) }
                val best = fresh.maxByOrNull { it.source.priority }
                    ?: perSource.values.maxByOrNull { it.atMillis }
                best?.let { put(signal, it) }
            }
        }
        _snapshot.value = IduCarSignalsSnapshot(readings)
    }

    companion object {
        /** A reading older than this is ignored, even if no newer one arrived. */
        const val STALENESS_MS = 5_000L

        /** Anything above this is not a road vehicle; reject sensor glitches. */
        const val MAX_SPEED_KMH = 300f

        internal fun isPlausible(signal: IduCarSignal, value: Float): Boolean = when {
            value.isNaN() || value.isInfinite() || value < 0f -> false
            signal == IduCarSignal.SPEED_KMH && value > MAX_SPEED_KMH -> false
            else -> true
        }
    }
}
