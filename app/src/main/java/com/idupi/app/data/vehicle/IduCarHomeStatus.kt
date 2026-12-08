package com.idupi.app.data.vehicle

import com.idupi.app.data.vehicle.obd.ObdState
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/** Visual tone of a home status chip. */
enum class IduCarChipTone {
    NEUTRAL,
    OK,
    WARN,
    DANGER,
    ACCENT,
}

/** One compact chip on the projected "Mi Auto" home. */
data class IduCarHomeChip(
    val id: String,
    val label: String,
    val value: String,
    val tag: String? = null,
    val hint: String? = null,
    val tone: IduCarChipTone = IduCarChipTone.NEUTRAL,
)

/** Everything the pure home-status builder needs, already freshness-filtered. */
data class IduCarHomeInput(
    val speedKmh: Float?,
    val speedSource: IduCarSignalSource?,
    val gpsPermissionGranted: Boolean,
    val coolantC: Float?,
    val voltageV: Float?,
    val rpm: Float?,
    val obdEnabled: Boolean,
    val obdState: ObdState,
    val vehicle: VehicleProfile?,
    val records: List<MaintenanceRecord>,
    val todayIso: String,
    val alertsCount: Int,
    val health: IduCarCarHealth,
)

/**
 * Pure status chips for the A3 home. The speed chip feeds the gauge; the rest
 * are ordered by importance so the compact layout can take the first
 * [COMPACT_CHIP_LIMIT] and the detail panel shows everything.
 */
object IduCarHomeStatus {

    const val COMPACT_CHIP_LIMIT = 4

    fun speed(input: IduCarHomeInput): IduCarHomeChip {
        val speed = input.speedKmh?.takeIf { !it.isNaN() }
        val tag = if (speed != null) speedSourceTag(input.speedSource) else null
        val hint = if (speed == null) {
            if (input.gpsPermissionGranted) {
                "Esperando GPS"
            } else {
                "Activa la velocidad por GPS en el teléfono"
            }
        } else {
            null
        }
        return IduCarHomeChip(
            id = "speed",
            label = "Velocidad",
            value = speed?.roundToInt()?.toString() ?: "—",
            tag = tag,
            hint = hint,
            tone = IduCarChipTone.ACCENT,
        )
    }

    fun chips(input: IduCarHomeInput): List<IduCarHomeChip> = buildList {
        add(
            IduCarHomeChip(
                id = "alerts",
                label = "Alertas",
                value = input.alertsCount.toString(),
                tone = if (input.alertsCount > 0) IduCarChipTone.WARN else IduCarChipTone.NEUTRAL,
            ),
        )

        if (input.health.engine != IduCarCarSeverity.OK) {
            add(
                IduCarHomeChip(
                    id = "engine",
                    label = "Motor",
                    value = "Revisar",
                    tone = IduCarChipTone.DANGER,
                ),
            )
        }

        if (input.vehicle != null) {
            maintenanceChip(input.vehicle, input.records, input.todayIso)?.let(::add)
        }

        if (input.obdEnabled) {
            add(
                IduCarHomeChip(
                    id = "obd",
                    label = "OBD",
                    value = obdLabel(input.obdState),
                    tone = obdTone(input.obdState),
                ),
            )
        }

        if (input.obdEnabled && input.obdState is ObdState.On) {
            input.coolantC?.let { coolant ->
                add(
                    IduCarHomeChip(
                        id = "coolant",
                        label = "Refrigerante",
                        value = "${coolant.roundToInt()} °C",
                        tone = severityTone(input.health.coolant),
                    ),
                )
            }
            input.voltageV?.let { voltage ->
                add(
                    IduCarHomeChip(
                        id = "voltage",
                        label = "Batería",
                        value = String.format(java.util.Locale.US, "%.1f V", voltage),
                        tone = severityTone(input.health.battery),
                    ),
                )
            }
            input.rpm?.let { rpm ->
                add(
                    IduCarHomeChip(
                        id = "rpm",
                        label = "RPM",
                        value = rpm.roundToInt().toString(),
                    ),
                )
            }
        }

        if (input.vehicle != null) {
            add(
                IduCarHomeChip(
                    id = "km",
                    label = "Kilometraje",
                    value = "${VehicleMaintenancePolicy.formatKm(input.vehicle.odometerKm)} km",
                ),
            )
        }
    }

    /**
     * Next maintenance from the existing policy. Due/overdue reminders win;
     * otherwise the nearest future km or date target is shown, so the owner
     * sees "Aceite · en 1.200 km" even before the 1.000 km due window.
     * Returns null when the vehicle has no scheduled target at all.
     */
    fun nextServiceChip(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        todayIso: String,
    ): IduCarHomeChip? {
        val reminder = VehicleMaintenancePolicy.computeReminders(vehicle, records, todayIso)
            .maxByOrNull { it.status.ordinal }
        if (reminder != null) {
            return IduCarHomeChip(
                id = "maintenance",
                label = shortLabel(reminder.record),
                value = valueFromReminder(reminder.reason),
                tone = when (reminder.status) {
                    MaintenanceStatus.OVERDUE -> IduCarChipTone.DANGER
                    MaintenanceStatus.DUE_SOON -> IduCarChipTone.WARN
                    MaintenanceStatus.OK -> IduCarChipTone.OK
                },
            )
        }

        val vehicleRecords = records.filter { it.vehicleId == vehicle.id }
        val kmCandidate = vehicleRecords.mapNotNull { record ->
            val due = record.nextDueKm ?: return@mapNotNull null
            if (due <= 0 || vehicle.odometerKm <= 0 || due <= vehicle.odometerKm) {
                return@mapNotNull null
            }
            val remaining = due - vehicle.odometerKm
            Triple(remaining, record, "en ${VehicleMaintenancePolicy.formatKm(remaining)} km")
        }.minByOrNull { it.first }
        if (kmCandidate != null) {
            return IduCarHomeChip(
                id = "maintenance",
                label = shortLabel(kmCandidate.second),
                value = kmCandidate.third,
                tone = IduCarChipTone.OK,
            )
        }

        val today = runCatching { LocalDate.parse(todayIso) }.getOrNull()
        if (today != null) {
            val dateCandidate = vehicleRecords.mapNotNull { record ->
                val raw = record.nextDueDateIso.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val target = runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
                    ?: return@mapNotNull null
                val days = ChronoUnit.DAYS.between(today, target)
                if (days <= 0L) return@mapNotNull null
                Triple(days, record, "en $days días")
            }.minByOrNull { it.first }
            if (dateCandidate != null) {
                return IduCarHomeChip(
                    id = "maintenance",
                    label = shortLabel(dateCandidate.second),
                    value = dateCandidate.third,
                    tone = IduCarChipTone.OK,
                )
            }
        }

        return null
    }

    /**
     * Status chip used by the detail views. It keeps the friendly "Al día"
     * line when [nextServiceChip] finds no scheduled target.
     */
    fun maintenanceChip(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        todayIso: String,
    ): IduCarHomeChip? = nextServiceChip(vehicle, records, todayIso)
        ?: IduCarHomeChip(
            id = "maintenance",
            label = "Mantención",
            value = "Al día",
            tone = IduCarChipTone.OK,
        )

    private fun shortLabel(record: MaintenanceRecord): String = when (record.category) {
        MaintenanceCategory.OIL_CHANGE -> "Aceite"
        MaintenanceCategory.SERVICE -> "Mantención"
        MaintenanceCategory.TIRES -> "Neumáticos"
        MaintenanceCategory.BRAKES -> "Frenos"
        MaintenanceCategory.INSPECTION -> "Revisión técnica"
        MaintenanceCategory.BATTERY -> "Batería"
        MaintenanceCategory.FUEL -> "Combustible"
        MaintenanceCategory.REPAIR -> "Reparación"
        MaintenanceCategory.OTHER -> record.title.take(18).ifBlank { "Servicio" }
    }

    private fun valueFromReminder(reason: String): String = when {
        reason.startsWith("faltan ") ->
            "en " + reason.removePrefix("faltan ").substringBefore(" (")
        reason.startsWith("vencida por ") ->
            "vencida " + reason.removePrefix("vencida por ").substringBefore(" (")
        reason.startsWith("alcanzó la meta") -> "vencida"
        reason.startsWith("vence en ") ->
            reason.removePrefix("vence en ").substringBefore(" (")
        reason.startsWith("vence hoy") -> "hoy"
        reason.startsWith("vencida hace") -> "vencida"
        else -> "revisar"
    }

    fun obdLabel(state: ObdState): String = when (state) {
        ObdState.Off -> "Desconectado"
        ObdState.Connecting -> "Conectando…"
        is ObdState.On -> "Conectado"
        is ObdState.Error -> "Error"
    }

    fun obdTone(state: ObdState): IduCarChipTone = when (state) {
        is ObdState.On -> IduCarChipTone.OK
        ObdState.Connecting, is ObdState.Error -> IduCarChipTone.WARN
        ObdState.Off -> IduCarChipTone.NEUTRAL
    }

    private fun speedSourceTag(source: IduCarSignalSource?): String? = when (source) {
        IduCarSignalSource.GPS -> "GPS"
        IduCarSignalSource.OBD -> "OBD"
        IduCarSignalSource.CAR -> "AUTO"
        null -> null
    }

    private fun severityTone(severity: IduCarCarSeverity): IduCarChipTone = when (severity) {
        IduCarCarSeverity.OK -> IduCarChipTone.NEUTRAL
        IduCarCarSeverity.WARN -> IduCarChipTone.WARN
        IduCarCarSeverity.DANGER -> IduCarChipTone.DANGER
    }
}
