package com.idupi.app.data.vehicle

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * R10g: live vehicle readings the cockpit already has. The caller only fills
 * values that are fresh (the signal bus decides freshness); a null field means
 * "no data right now" and is skipped silently by [VehicleSpokenStatusPolicy].
 */
data class VehicleLiveSnapshot(
    val coolantC: Float? = null,
    val batteryV: Float? = null,
    val rpm: Float? = null,
    val speedKmh: Float? = null,
    /** Diagnostic trouble codes, when a source can count them. */
    val dtcCount: Int? = null,
)

/**
 * R10g: builds the spoken "estado del vehículo" briefing.
 *
 * Pure: the caller passes the garage state, today and the live snapshot, so
 * the owner hears name + odometer, live health warnings, maintenance, next
 * service, last trip and the seasonal permiso reminder in a stable order.
 * Missing data is skipped silently; nothing is invented. Output stays within
 * [MAX_SENTENCES] short TTS-friendly sentences, dropping the least actionable
 * ones (last trip, then next service) when the seasonal hint needs room.
 */
object VehicleSpokenStatusPolicy {

    const val MAX_SENTENCES = 5

    private const val NO_VEHICLE_REPLY =
        "Todavía no tienes un vehículo registrado. Agrégalo en la pestaña Vehículo de IDUPI."

    private val MONTHS = listOf(
        "enero", "febrero", "marzo", "abril", "mayo", "junio",
        "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre",
    )

    private enum class Section {
        NAME,
        HEALTH,
        MAINTENANCE,
        NEXT_SERVICE,
        LAST_TRIP,
        PERMIT,
    }

    fun build(
        state: VehicleGarageState,
        today: LocalDate,
        live: VehicleLiveSnapshot? = null,
    ): String {
        val vehicle = state.activeVehicle ?: return NO_VEHICLE_REPLY
        val records = state.recordsFor(vehicle.id)
        val parts = mutableListOf<Pair<Section, String>>()
        parts += Section.NAME to nameLine(vehicle)
        live?.let { snapshot ->
            healthLine(snapshot)?.let { parts += Section.HEALTH to it }
        }
        parts += Section.MAINTENANCE to maintenanceLine(vehicle, records, today)
        nextServiceLine(vehicle, records, today)?.let {
            parts += Section.NEXT_SERVICE to it
        }
        lastTripLine(state, vehicle)?.let { parts += Section.LAST_TRIP to it }
        permitLine(vehicle, today)?.let { parts += Section.PERMIT to it }

        while (parts.sumOf { sentenceCount(it.second) } > MAX_SENTENCES) {
            val lastTrip = parts.indexOfFirst { it.first == Section.LAST_TRIP }
            val nextService = parts.indexOfFirst { it.first == Section.NEXT_SERVICE }
            val drop = if (lastTrip >= 0) lastTrip else nextService
            if (drop < 0) break
            parts.removeAt(drop)
        }
        return parts.joinToString(" ") { it.second }
    }

    private fun nameLine(vehicle: VehicleProfile): String =
        if (vehicle.odometerKm > 0) {
            "${vehicle.displayTitle} marca " +
                "${VehicleMaintenancePolicy.formatKm(vehicle.odometerKm)} kilómetros."
        } else {
            "${vehicle.displayTitle}."
        }

    private fun healthLine(live: VehicleLiveSnapshot): String? {
        val hasReading = live.coolantC != null || live.batteryV != null ||
            live.rpm != null || live.speedKmh != null ||
            (live.dtcCount ?: 0) > 0
        if (!hasReading) return null

        val health = IduCarCarHealthPolicy.reduce(
            coolantC = live.coolantC,
            voltageV = live.batteryV,
            rpm = live.rpm,
            speedKmh = live.speedKmh,
            milOn = (live.dtcCount ?: 0) > 0,
        )
        val warnings = mutableListOf<String>()
        when (health.coolant) {
            IduCarCarSeverity.DANGER -> warnings +=
                "El refrigerante está muy caliente: ${degrees(live.coolantC)} grados Celsius."
            IduCarCarSeverity.WARN -> warnings +=
                "El refrigerante está a ${degrees(live.coolantC)} grados; conviene revisarlo."
            IduCarCarSeverity.OK -> Unit
        }
        when (health.battery) {
            IduCarCarSeverity.DANGER -> warnings +=
                "La batería está baja: ${volts(live.batteryV)} voltios."
            IduCarCarSeverity.WARN -> warnings +=
                "La batería marca ${volts(live.batteryV)} voltios; conviene revisarla."
            IduCarCarSeverity.OK -> Unit
        }
        val dtcCount = live.dtcCount ?: 0
        if (dtcCount > 0) {
            val noun = if (dtcCount == 1) "código de falla" else "códigos de falla"
            warnings += "El auto reporta $dtcCount $noun."
        }
        // The briefing is capped at five sentences; the two most urgent
        // warnings win when a third would break the budget.
        return if (warnings.isEmpty()) "El motor se ve bien." else warnings.take(2).joinToString(" ")
    }

    private fun maintenanceLine(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        today: LocalDate,
    ): String {
        val reminders = VehicleMaintenancePolicy.computeReminders(
            vehicle = vehicle,
            records = records,
            todayIso = today.toString(),
        )
        if (reminders.isEmpty()) return "Tus mantenciones están al día."

        val overdue = reminders.filter { it.status == MaintenanceStatus.OVERDUE }
        if (overdue.isNotEmpty()) {
            val detail = overdue.take(2).joinToString("; ") {
                "${it.record.title} (${it.reason})"
            }
            val noun = if (overdue.size == 1) "mantención vencida" else "mantenciones vencidas"
            return "Tienes ${overdue.size} $noun: $detail."
        }
        val soon = reminders.filter { it.status == MaintenanceStatus.DUE_SOON }
        val detail = soon.take(2).joinToString("; ") {
            "${it.record.title} (${it.reason})"
        }
        return "Próximamente: $detail."
    }

    /**
     * The nearest target still outside the due-soon window, so it does not
     * repeat a reminder already spoken above. Only the latest record of each
     * category counts, matching [VehicleMaintenancePolicy.computeReminders].
     */
    private fun nextServiceLine(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        today: LocalDate,
    ): String? {
        val latest = latestPerCategory(records)
        val kmTargets = latest.mapNotNull { record ->
            val dueKm = record.nextDueKm ?: return@mapNotNull null
            if (vehicle.odometerKm <= 0) return@mapNotNull null
            val remaining = dueKm - vehicle.odometerKm
            if (remaining > VehicleMaintenancePolicy.DUE_SOON_KM_WINDOW) {
                record to remaining
            } else {
                null
            }
        }
        kmTargets.minByOrNull { it.second }?.let { (record, remaining) ->
            return "Próximo servicio: ${record.title} a los " +
                "${VehicleMaintenancePolicy.formatKm(remaining)} kilómetros."
        }

        val dateTargets = latest.mapNotNull { record ->
            val dueDate = parseIsoDate(record.nextDueDateIso) ?: return@mapNotNull null
            val days = ChronoUnit.DAYS.between(today, dueDate)
            if (days > VehicleMaintenancePolicy.DUE_SOON_DAYS_WINDOW) {
                record to dueDate
            } else {
                null
            }
        }
        dateTargets.minByOrNull { ChronoUnit.DAYS.between(today, it.second) }
            ?.let { (record, dueDate) ->
                return "Próximo servicio: ${record.title} el ${spokenDate(dueDate)}."
            }
        return null
    }

    private fun latestPerCategory(records: List<MaintenanceRecord>): List<MaintenanceRecord> {
        val seen = HashSet<MaintenanceCategory>()
        return records
            .sortedWith(
                compareByDescending<MaintenanceRecord> { it.dateIso }
                    .thenByDescending { it.createdAtMillis },
            )
            .filter { record ->
                if (record.category == MaintenanceCategory.OTHER ||
                    record.category == MaintenanceCategory.REPAIR
                ) {
                    true
                } else {
                    seen.add(record.category)
                }
            }
    }

    private fun lastTripLine(state: VehicleGarageState, vehicle: VehicleProfile): String? {
        val trip = state.lastTrip?.takeIf { it.vehicleId == vehicle.id } ?: return null
        if (trip.distanceKm <= 0.0) return null
        return "Último viaje: ${spokenDistance(trip.distanceKm)} en " +
            "${spokenDuration(trip.durationMillis)}."
    }

    /**
     * R10f: in the first quarter the permiso de circulación is due on March
     * 31. A missing permit or one paid for a previous year earns the hint; the
     * current-year amount is only spoken when [PermitCirculationPolicy] can
     * compute it for that year.
     */
    private fun permitLine(vehicle: VehicleProfile, today: LocalDate): String? {
        if (today.monthValue !in 1..3) return null
        val permit = vehicle.documents.permit
        if (permit != null && permit.year >= today.year) return null
        val amount = currentYearPermitAmount(permit, today.year)
        val base = "Recuerda pagar el permiso de circulación antes del 31 de marzo"
        return if (amount != null && amount > 0L) {
            "$base; este año cuesta ${spokenPesos(amount)} pesos."
        } else {
            "$base."
        }
    }

    private fun currentYearPermitAmount(permit: VehiclePermitInfo?, year: Int): Long? {
        if (permit == null || permit.tasacionFiscalClp <= 0L) return null
        val utm = PermitCirculationPolicy.utmJanuary(year) ?: return null
        return PermitCirculationPolicy.compute(permit.tasacionFiscalClp, utm)
    }

    private fun spokenDistance(km: Double): String {
        if (km < 1.0) return "${(km * 1_000.0).roundToInt()} metros"
        val formatted = String.format(Locale.US, "%.1f", km).replace('.', ',')
        return "$formatted kilómetros"
    }

    private fun spokenDuration(millis: Long): String {
        val totalMinutes = millis / 60_000L
        if (totalMinutes < 1L) return "menos de un minuto"
        val hours = totalMinutes / 60L
        val minutes = totalMinutes % 60L
        val hourPart = when {
            hours <= 0L -> null
            hours == 1L -> "1 hora"
            else -> "$hours horas"
        }
        val minutePart = when {
            minutes <= 0L -> null
            minutes == 1L -> "1 minuto"
            else -> "$minutes minutos"
        }
        return listOfNotNull(hourPart, minutePart).joinToString(" ")
    }

    private fun spokenPesos(amount: Long): String =
        VehicleDocumentsFormat.clp(amount).removePrefix("$")

    private fun spokenDate(date: LocalDate): String =
        "${date.dayOfMonth} de ${MONTHS[date.monthValue - 1]} de ${date.year}"

    private fun degrees(value: Float?): String =
        String.format(Locale.US, "%.0f", value ?: 0f)

    private fun volts(value: Float?): String =
        String.format(Locale.US, "%.1f", value ?: 0f).replace('.', ',')

    private fun parseIsoDate(raw: String): LocalDate? =
        runCatching { LocalDate.parse(raw.trim()) }.getOrNull()

    /** `"Uno. Dos."` counts two; Chilean thousands dots are always followed by a digit. */
    private fun sentenceCount(text: String): Int = text.split(". ").size
}
