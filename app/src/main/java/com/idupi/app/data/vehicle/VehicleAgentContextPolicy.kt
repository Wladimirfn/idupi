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
 * and year, its odometer, the R10e spec sheet, the R10f permit and market
 * value, the last committed trip, the next service from
 * [IduCarHomeStatus.nextServiceChip], and the short titles of the open
 * maintenance reminders. The plate, addresses, destinations and contacts are
 * never rendered. [build] returns an empty string when no vehicle is stored,
 * and the result is bounded to [MAX_CHARS] characters.
 *
 * Part order is identity, odometer, spec sheet, permit, market value, last
 * trip, next service, open alerts. [bound] cuts from the end, so when the
 * budget is exceeded the alerts are dropped first, then the service, trip,
 * market, permit and spec line, keeping the most stable facts (who the car is
 * and how many kilometres it has) longest.
 */
object VehicleAgentContextPolicy {

    /** Hard cap for the full summary, so prompts keep their budget. */
    const val MAX_CHARS = 900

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
        specLine(vehicle.specs)?.let { parts += it }
        permitLine(vehicle.documents.permit)?.let { parts += it }
        marketLine(vehicle.documents.marketValue)?.let { parts += it }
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

    /**
     * R10e: one compact line with the spec-sheet facts an agent needs to
     * answer questions about the car. Only present rows are rendered, so a
     * partial hand-filled sheet never shows empty labels.
     */
    private fun specLine(sheet: VehicleSpecSheet?): String? {
        if (sheet == null || sheet.isEmpty) return null
        val clauses = mutableListOf<String>()
        val engine = listOf(
            sheet.value(VehicleSpecKey.ENGINE_TYPE),
            sheet.value(VehicleSpecKey.DISPLACEMENT),
        ).filter { it.isNotEmpty() }.joinToString(" ")
        if (engine.isNotEmpty()) {
            val cylinders = sheet.value(VehicleSpecKey.CYLINDERS)
                .let { if (it.isEmpty()) "" else ", $it cilindros" }
            clauses += "motor $engine$cylinders"
        }
        sheet.value(VehicleSpecKey.MAX_POWER)
            .takeIf { it.isNotEmpty() }?.let { clauses += it }
        sheet.value(VehicleSpecKey.MAX_TORQUE)
            .takeIf { it.isNotEmpty() }?.let { clauses += it }
        val transmission = sheet.value(VehicleSpecKey.TRANSMISSION_TYPE)
        val finalDrive = sheet.value(VehicleSpecKey.FINAL_DRIVE)
        when {
            transmission.isEmpty() && finalDrive.isEmpty() -> Unit
            transmission.isEmpty() -> clauses += "relación final $finalDrive"
            finalDrive.isEmpty() -> clauses += transmission
            else -> clauses += "$transmission, relación final $finalDrive"
        }
        sheet.value(VehicleSpecKey.TIRES)
            .takeIf { it.isNotEmpty() }?.let { clauses += "neumáticos $it" }
        sheet.value(VehicleSpecKey.FUEL_TANK)
            .takeIf { it.isNotEmpty() }?.let { clauses += "estanque $it" }
        sheet.value(VehicleSpecKey.CURB_WEIGHT)
            .takeIf { it.isNotEmpty() }?.let { clauses += "peso $it" }
        val version = sheet.versionLabel.trim()
        if (version.isEmpty() && clauses.isEmpty()) return null
        val head = if (version.isEmpty()) "" else "$version; "
        return "Ficha: $head${clauses.joinToString("; ")}."
    }

    /**
     * R10f: one line with the permit the owner stored. It is placed right
     * after the spec sheet so the agent can answer cost questions without
     * ever seeing the plate.
     */
    private fun permitLine(permit: VehiclePermitInfo?): String? {
        if (permit == null || permit.year <= 0) return null
        if (permit.tasacionFiscalClp <= 0L && permit.permisoClp <= 0L) return null
        return "Permiso ${permit.year}: tasación fiscal " +
            "${VehicleDocumentsFormat.clp(permit.tasacionFiscalClp)}, " +
            "permiso ${VehicleDocumentsFormat.clp(permit.permisoClp)}."
    }

    /** R10f: the referential market range, when at least one bound exists. */
    private fun marketLine(value: VehicleMarketValue?): String? {
        if (value == null) return null
        val range = VehicleDocumentsFormat.range(
            value.minClp?.takeIf { it > 0L },
            value.maxClp?.takeIf { it > 0L },
        ) ?: return null
        val asOf = value.asOfIso.trim()
        val date = if (asOf.isEmpty()) "" else " ($asOf)"
        return "Valor comercial referencial: $range$date."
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
