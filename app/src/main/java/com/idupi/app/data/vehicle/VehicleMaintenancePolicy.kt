package com.idupi.app.data.vehicle

import java.text.NumberFormat
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Urgency level for an upcoming or overdue vehicle maintenance item. */
enum class MaintenanceStatus {
    OK,
    DUE_SOON,
    OVERDUE,
}

/** Computed maintenance reminder for a vehicle record with a due km or date. */
data class MaintenanceReminder(
    val record: MaintenanceRecord,
    val status: MaintenanceStatus,
    val reason: String,
)

/**
 * Pure JVM domain rules for vehicle maintenance tracking, spoken vehicle
 * briefings, and IDUCar steering-wheel key routing.
 */
object VehicleMaintenancePolicy {

    const val DUE_SOON_KM_WINDOW = 1_000
    const val DUE_SOON_DAYS_WINDOW = 30L
    const val MAX_QUICK_APPS = 5

    // Standard Android KeyEvent codes (mirrored as constants for pure JVM tests).
    const val KEYCODE_SEARCH = 84
    const val KEYCODE_HEADSETHOOK = 79
    const val KEYCODE_ASSIST = 219
    const val KEYCODE_VOICE_ASSIST = 231

    /** Common driving-friendly apps auto-pinned when installed on first launch. */
    val PREFERRED_QUICK_APP_PACKAGES = listOf(
        "com.waze",
        "com.google.android.apps.maps",
        "com.spotify.music",
        "com.google.android.apps.youtube.music",
        "com.google.android.youtube",
        "com.whatsapp",
    )

    private val CAR_AND_SYSTEM_TOKENS = listOf(
        "radio", "car", "auto", "camera", "camara", "dvr", "bluetooth", "dialer",
        "phone", "telefono", "settings", "ajustes", "config", "autokit", "zlink",
        "carlink", "tlink", "aux", "equalizer", "dsp", "obd", "torque", "vehicle",
        "vehiculo", "clima", "tpms", "canbus", "mirror",
    )

    private val NAV_AND_MEDIA_TOKENS = listOf(
        "waze", "maps", "mapa", "youtube", "spotify", "music", "musica", "netflix",
        "prime", "disney", "vlc", "plex", "podcast", "audible", "whatsapp",
        "telegram", "tunein", "deezer", "tidal", "applemusic", "navigation",
    )

    private val STANDARD_VOICE_KEYCODES = setOf(
        KEYCODE_VOICE_ASSIST,
        KEYCODE_ASSIST,
        KEYCODE_SEARCH,
        KEYCODE_HEADSETHOOK,
    )

    /**
     * Evaluates upcoming and overdue maintenance reminders for [vehicle] against
     * [todayIso] (`yyyy-MM-dd`). Only the most recent record per category is
     * checked for due reminders so older completed services do not cause false
     * alerts once a newer service of the same category is logged.
     */
    fun computeReminders(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        todayIso: String,
    ): List<MaintenanceReminder> {
        val today = parseIsoDate(todayIso)
        val vehicleRecords = records
            .filter { it.vehicleId == vehicle.id }
            .sortedWith(
                compareByDescending<MaintenanceRecord> { it.dateIso }
                    .thenByDescending { it.createdAtMillis }
            )

        // Keep latest record per category for due checks (except OTHER / REPAIR which are unique).
        val seenCategories = HashSet<MaintenanceCategory>()
        val candidates = vehicleRecords.filter { record ->
            if (record.category == MaintenanceCategory.OTHER ||
                record.category == MaintenanceCategory.REPAIR
            ) {
                true
            } else {
                seenCategories.add(record.category)
            }
        }

        val out = mutableListOf<MaintenanceReminder>()
        for (record in candidates) {
            val kmCheck = evaluateKmDue(vehicle.odometerKm, record.nextDueKm)
            val dateCheck = evaluateDateDue(today, record.nextDueDateIso)
            val worst = listOfNotNull(kmCheck, dateCheck)
                .maxByOrNull { it.first.ordinal } ?: continue
            if (worst.first != MaintenanceStatus.OK) {
                out += MaintenanceReminder(
                    record = record,
                    status = worst.first,
                    reason = worst.second,
                )
            }
        }
        return out.sortedByDescending { it.status.ordinal }
    }

    /** Highest urgency across all active reminders for a vehicle. */
    fun overallStatus(
        vehicle: VehicleProfile,
        records: List<MaintenanceRecord>,
        todayIso: String,
    ): MaintenanceStatus =
        computeReminders(vehicle, records, todayIso)
            .maxOfOrNull { it.status }
            ?: MaintenanceStatus.OK

    /** Builds a concise, natural Spanish spoken briefing for IDUCar's "Mi auto" action. */
    fun buildVehicleSpokenBriefing(
        vehicle: VehicleProfile?,
        records: List<MaintenanceRecord>,
        todayIso: String,
    ): String {
        if (vehicle == null) {
            return "Todavía no tienes un vehículo registrado. Agrégalo en la pestaña Vehículo de IDUPI."
        }
        val kmText = if (vehicle.odometerKm > 0) {
            " con ${formatKm(vehicle.odometerKm)} kilómetros"
        } else {
            ""
        }
        val reminders = computeReminders(vehicle, records, todayIso)
        if (reminders.isEmpty()) {
            val latest = records
                .filter { it.vehicleId == vehicle.id }
                .maxByOrNull { it.dateIso }
            return if (latest != null) {
                "${vehicle.displayTitle}$kmText. Todas tus mantenciones están al día. " +
                    "Último registro: ${latest.title} el ${latest.dateIso}."
            } else {
                "${vehicle.displayTitle}$kmText. Sin mantenciones pendientes registradas."
            }
        }
        val overdue = reminders.filter { it.status == MaintenanceStatus.OVERDUE }
        val soon = reminders.filter { it.status == MaintenanceStatus.DUE_SOON }
        val parts = mutableListOf<String>()
        parts += "${vehicle.displayTitle}$kmText."
        if (overdue.isNotEmpty()) {
            val detail = overdue.take(2).joinToString("; ") { "${it.record.title} (${it.reason})" }
            val noun = if (overdue.size == 1) "mantención vencida" else "mantenciones vencidas"
            parts += "Tienes ${overdue.size} $noun: $detail."
        }
        if (soon.isNotEmpty()) {
            val detail = soon.take(2).joinToString("; ") { "${it.record.title} (${it.reason})" }
            parts += "Próximamente: $detail."
        }
        return parts.joinToString(" ")
    }

    /** Returns true when a hardware KeyEvent code should trigger IDUCar hands-free voice. */
    fun isSteeringVoiceTrigger(keyCode: Int, config: IduCarConfig): Boolean {
        if (keyCode <= 0) return false
        if (config.steeringVoiceKeyCode != null && keyCode == config.steeringVoiceKeyCode) {
            return true
        }
        return keyCode in STANDARD_VOICE_KEYCODES
    }

    /** Matches an incoming Bluetooth device name against the active vehicle's saved BT name. */
    fun matchesCarBluetooth(deviceName: String?, vehicle: VehicleProfile?): Boolean {
        val target = vehicle?.bluetoothName?.trim().orEmpty()
        val connected = deviceName?.trim().orEmpty()
        if (target.length < 3 || connected.isEmpty()) return false
        return connected.equals(target, ignoreCase = true) ||
            connected.contains(target, ignoreCase = true)
    }

    /** True for factory head-unit, OEM car utilities, or preinstalled system apps. */
    fun isCarOrSystemApp(app: CarQuickApp): Boolean {
        if (app.isSystemApp) return true
        val haystack = "${app.packageName} ${app.label}".lowercase()
        return CAR_AND_SYSTEM_TOKENS.any { haystack.contains(it) }
    }

    /** True for navigation, audio/video streaming, and driver-friendly media apps. */
    fun isNavOrMediaApp(app: CarQuickApp): Boolean {
        if (app.packageName in PREFERRED_QUICK_APP_PACKAGES) return true
        val haystack = "${app.packageName} ${app.label}".lowercase()
        return NAV_AND_MEDIA_TOKENS.any { haystack.contains(it) }
    }

    fun formatKm(km: Int): String =
        NumberFormat.getIntegerInstance(Locale.forLanguageTag("es-CL")).format(km)

    private fun evaluateKmDue(currentKm: Int, nextDueKm: Int?): Pair<MaintenanceStatus, String>? {
        if (nextDueKm == null || nextDueKm <= 0 || currentKm <= 0) return null
        val remaining = nextDueKm - currentKm
        return when {
            remaining < 0 -> MaintenanceStatus.OVERDUE to
                "vencida por ${formatKm(-remaining)} km (meta ${formatKm(nextDueKm)} km)"
            remaining == 0 -> MaintenanceStatus.OVERDUE to
                "alcanzó la meta de ${formatKm(nextDueKm)} km"
            remaining <= DUE_SOON_KM_WINDOW -> MaintenanceStatus.DUE_SOON to
                "faltan ${formatKm(remaining)} km (meta ${formatKm(nextDueKm)} km)"
            else -> MaintenanceStatus.OK to ""
        }
    }

    private fun evaluateDateDue(today: LocalDate?, nextDueDateIso: String): Pair<MaintenanceStatus, String>? {
        if (today == null || nextDueDateIso.isBlank()) return null
        val target = parseIsoDate(nextDueDateIso) ?: return null
        val days = ChronoUnit.DAYS.between(today, target)
        return when {
            days < 0 -> MaintenanceStatus.OVERDUE to "vencida hace ${-days} días ($nextDueDateIso)"
            days == 0L -> MaintenanceStatus.OVERDUE to "vence hoy ($nextDueDateIso)"
            days <= DUE_SOON_DAYS_WINDOW -> MaintenanceStatus.DUE_SOON to
                "vence en $days días ($nextDueDateIso)"
            else -> MaintenanceStatus.OK to ""
        }
    }

    private fun parseIsoDate(raw: String): LocalDate? =
        runCatching { LocalDate.parse(raw.trim()) }.getOrNull()
}
