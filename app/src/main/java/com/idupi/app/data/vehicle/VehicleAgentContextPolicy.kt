package com.idupi.app.data.vehicle

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * R10c: compact, content-safe vehicle summary injected into agent prompts.
 *
 * Only data already stored in the garage is read: the car's name, make, model
 * and year, its odometer, the last committed trip, the next service from
 * [IduCarHomeStatus.nextServiceChip], and the short titles of the open
 * maintenance reminders. The plate, addresses, destinations and contacts are
 * never rendered. [build] returns an empty string when no vehicle is stored,
 * and the result is bounded to [MAX_CHARS] characters.
 */
object VehicleAgentContextPolicy {

    /** Hard cap for the full summary, so prompts keep their budget. */
    const val MAX_CHARS = 600

    /** At most three alert titles: the agent only needs the open issues. */
    const val MAX_ALERTS = 3

    private const val MAX_TITLE_CHARS = 28
    private const val MIN_TRIP_KM = 0.1
    private val SPANISH = Locale.forLanguageTag("es-CL")
    private val TRIP_TIME_FORMAT = DateTimeFormatter.ofPattern("dd-MM-yyyy HH:mm", SPANISH)

    /**
     * Builds the neutral-Spanish summary for [state]'s active vehicle.
     * [todayIso] is `yyyy-MM-dd`; [timeZone] formats the last trip's end.
     */
    fun build(
        state: VehicleGarageState,
        todayIso: String,
        timeZone: ZoneId = ZoneId.systemDefault(),
    ): String {
        val vehicle = state.activeVehicle ?: return ""
        val parts = mutableListOf<String>()
        parts += "Auto: ${identity(vehicle)}."
        if (vehicle.odometerKm > 0) {
            parts += "Odómetro: ${VehicleMaintenancePolicy.formatKm(vehicle.odometerKm)} km."
        }
        state.lastTrip?.takeIf { trip ->
            trip.vehicleId == vehicle.id && trip.distanceKm >= MIN_TRIP_KM
        }?.let { trip ->
            val whenText = formatWhen(trip.endedAtMillis, timeZone)
            val suffix = if (whenText.isBlank()) "" else ", $whenText"
            parts += "Último viaje: ${formatDistance(trip.distanceKm)} en " +
                "${formatDuration(trip.durationMillis)}$suffix."
        }
        IduCarHomeStatus.nextServiceChip(vehicle, state.records, todayIso)?.let { chip ->
            parts += "Próximo servicio: ${chip.label}, ${chip.value}."
        }
        val alerts = VehicleMaintenancePolicy.computeReminders(vehicle, state.records, todayIso)
            .map { it.record.shortTitle() }
            .distinct()
            .take(MAX_ALERTS)
        if (alerts.isNotEmpty()) {
            parts += "Alertas de mantención abiertas: ${alerts.joinToString(", ")}."
        }
        return bound(parts.joinToString(" "))
    }

    private fun identity(vehicle: VehicleProfile): String {
        val makeModel = listOf(vehicle.brand, vehicle.model)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        val name = vehicle.name.trim()
        val headline = name.ifBlank {
            makeModel.ifBlank { "Mi vehículo" }
        }
        val extras = buildList {
            if (makeModel.isNotBlank() && !headline.contains(makeModel, ignoreCase = true)) {
                add(makeModel)
            }
            vehicle.year?.let { year ->
                if (!headline.contains(year.toString())) add(year.toString())
            }
        }
        return if (extras.isEmpty()) headline else "$headline (${extras.joinToString(" ")})"
    }

    private fun formatDistance(km: Double): String {
        val safe = if (km.isNaN() || km < 0.0) 0.0 else km
        return if (safe < 100.0) {
            String.format(SPANISH, "%.1f km", safe)
        } else {
            "${Math.round(safe)} km"
        }
    }

    private fun formatDuration(millis: Long): String {
        val minutes = millis.coerceAtLeast(0L) / 60_000L
        return when {
            minutes <= 0L -> "menos de 1 min"
            minutes < 60L -> "$minutes min"
            else -> {
                val hours = minutes / 60L
                val rest = minutes % 60L
                if (rest == 0L) "$hours h" else "$hours h $rest min"
            }
        }
    }

    private fun formatWhen(endedAtMillis: Long, timeZone: ZoneId): String =
        if (endedAtMillis <= 0L) {
            ""
        } else {
            TRIP_TIME_FORMAT.format(Instant.ofEpochMilli(endedAtMillis).atZone(timeZone))
        }

    private fun MaintenanceRecord.shortTitle(): String {
        val title = this.title.trim().ifBlank { category.label }
        return title.take(MAX_TITLE_CHARS).trimEnd()
    }

    private fun bound(text: String): String {
        if (text.length <= MAX_CHARS) return text
        val cut = text.take(MAX_CHARS)
        val lastSpace = cut.lastIndexOf(' ')
        return (if (lastSpace > MAX_CHARS - 40) cut.substring(0, lastSpace) else cut).trimEnd()
    }
}

/**
 * R10c: process-wide read of the current garage state for prompt injection.
 * Returns null on plain JVM unit tests where [com.idupi.app.IduPiApp] has not
 * started, so callers simply add no vehicle context.
 */
object VehicleAgentContextProvider {
    fun currentOrNull(todayIso: String = LocalDate.now().toString()): String? = try {
        val state = VehicleGarageProvider.getOrNull()?.state?.value ?: return null
        VehicleAgentContextPolicy.build(state, todayIso).ifBlank { null }
    } catch (_: Throwable) {
        null
    }
}
