package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/** Categories for vehicle service, maintenance, and ownership history. */
@Serializable
enum class MaintenanceCategory(val label: String) {
    OIL_CHANGE("Cambio de aceite"),
    SERVICE("Mantención general"),
    TIRES("Neumáticos y alineación"),
    BRAKES("Frenos"),
    INSPECTION("Revisión técnica / Permiso"),
    BATTERY("Batería"),
    FUEL("Combustible"),
    REPAIR("Reparación"),
    OTHER("Otro"),
}

/** One vehicle registered in the owner's local garage. */
@Serializable
data class VehicleProfile(
    val id: String,
    val name: String,
    val brand: String = "",
    val model: String = "",
    val year: Int? = null,
    val plate: String = "",
    val odometerKm: Int = 0,
    /** Optional factory head unit / firmware code (e.g. "77S2"). */
    val headUnitCode: String = "",
    /** Optional car Bluetooth device name used to detect driving sessions. */
    val bluetoothName: String = "",
    val createdAtMillis: Long = 0L,
    /** R10e: technical spec sheet; null until the owner loads or types one. */
    val specs: VehicleSpecSheet? = null,
    /** R10f: permit, market value and maintenance plan; each block is optional. */
    val documents: VehicleDocuments = VehicleDocuments(),
) {
    val displayTitle: String
        get() = name.ifBlank {
            listOf(brand, model).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "Mi vehículo" }
        }

    val subtitle: String
        get() = listOfNotNull(
            listOf(brand, model).filter { it.isNotBlank() }.joinToString(" ").takeIf { it.isNotBlank() },
            year?.toString(),
            plate.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
}

/**
 * R10b: the drive session whose distance is being credited to the odometer.
 * Only the last persisted cumulative distance is kept: the next checkpoint
 * adds the difference, so a crash loses at most one kilometre and a repeated
 * checkpoint never counts twice.
 */
@Serializable
data class DriveSessionProgress(
    val sessionId: String,
    val vehicleId: String,
    val lastCumulativeKm: Double = 0.0,
)

/** R10b: summary of the last drive committed to the active vehicle. */
@Serializable
data class DriveTripSummary(
    /** The projection session id; it makes the commit idempotent. */
    val sessionId: String,
    val vehicleId: String,
    val distanceKm: Double,
    val durationMillis: Long,
    val endedAtMillis: Long,
)

/** One maintenance or service event attached to a [VehicleProfile]. */
@Serializable
data class MaintenanceRecord(
    val id: String,
    val vehicleId: String,
    val category: MaintenanceCategory = MaintenanceCategory.SERVICE,
    val title: String,
    /** Service date in ISO `yyyy-MM-dd` format. */
    val dateIso: String,
    val odometerKm: Int? = null,
    val costText: String = "",
    val notes: String = "",
    /** Optional mileage target for the next scheduled service. */
    val nextDueKm: Int? = null,
    /** Optional date target (`yyyy-MM-dd`) for the next scheduled service. */
    val nextDueDateIso: String = "",
    val createdAtMillis: Long = 0L,
)

/** One Android app pinned to the IDUCar quick-launch touch rail or drawer. */
@Serializable
data class CarQuickApp(
    val packageName: String,
    val label: String,
    val isSystemApp: Boolean = false,
)

/** Role of this device in the local Wi-Fi/Hotspot IDUCar bridge. */
@Serializable
enum class IduCarBridgeRole(val label: String) {
    STANDALONE("Autónomo"),
    PHONE_HOST("Teléfono (Host)"),
    CAR_CLIENT("Pantalla del auto (AI Box)"),
}

/**
 * Persisted day/night preference for the IDUCar cockpit.
 *
 * AUTO is night when the car reports night OR the sun has set at the last
 * known location, with the 19:00-07:00 local time rule when there is no
 * location. A car signal of false never forces day.
 */
@Serializable
enum class IduCarThemeMode(val label: String) {
    AUTO("Auto"),
    DAY("Día"),
    NIGHT("Noche"),
}

/**
 * A3: which palette paints the IDUCar cockpit (day and night). FOLLOW_IDUPI
 * mirrors IDUPI's theme; a preset applies that palette to IDUCar only. Missing
 * in files written before this field existed, so they decode to FOLLOW_IDUPI
 * and keep the current purple cockpit as the default.
 */
@Serializable
enum class IduCarPaletteChoice(val label: String) {
    FOLLOW_IDUPI("Igual que IDUPI"),
    INDIGO("Índigo"),
    COBALT("Cobalto"),
    EMERALD("Esmeralda"),
    AMBER("Ámbar"),
    CORAL("Coral"),
}

/**
 * Factory paint colours of the Suzuki Celerio, applied to the imported 3D
 * model's paint material at runtime. [swatch] is the sRGB colour shown in the
 * picker; [baseColor] is linear RGB for the renderer, with a metallic and
 * roughness that give each finish its look (silver needs strong metal).
 */
@Serializable
enum class IduCarPaint(
    val label: String,
    val swatch: Long,
    val baseColor: FloatArray,
    val metallic: Float,
    val roughness: Float,
) {
    SILVER("Plata", 0xFFB8BCC2, floatArrayOf(0.80f, 0.81f, 0.84f), 0.72f, 0.30f),
    BLUE_METALLIC("Azul Metálico", 0xFF1F4FB8, floatArrayOf(0.00f, 0.10f, 0.59f), 0.53f, 0.05f),
    PEARL_RED("Rojo Perla", 0xFFB3121B, floatArrayOf(0.45f, 0.008f, 0.012f), 0.35f, 0.06f),
    PEARL_WHITE("Blanco Perla", 0xFFF1EFE8, floatArrayOf(0.82f, 0.80f, 0.76f), 0.12f, 0.08f),
    BROWN("Marrón", 0xFF5A3A26, floatArrayOf(0.10f, 0.045f, 0.022f), 0.55f, 0.10f),
    GRAY("Gris", 0xFF5E6268, floatArrayOf(0.11f, 0.12f, 0.13f), 0.70f, 0.14f),
}

/**
 * Resolves the persisted theme mode for files written before
 * [IduCarConfig.themeMode] existed: an explicit stored mode wins; otherwise the
 * legacy night flag maps to NIGHT/DAY and a missing flag means AUTO.
 */
internal fun migratedThemeMode(
    stored: IduCarThemeMode?,
    legacyNightMode: Boolean?,
): IduCarThemeMode = stored ?: when (legacyNightMode) {
    true -> IduCarThemeMode.NIGHT
    false -> IduCarThemeMode.DAY
    null -> IduCarThemeMode.AUTO
}

/** Local IDUCar cockpit configuration persisted alongside the garage. */
@Serializable
data class IduCarConfig(
    val quickApps: List<CarQuickApp> = emptyList(),
    /** Learned hardware KeyEvent code for the steering-wheel voice button, if set. */
    val steeringVoiceKeyCode: Int? = null,
    val steeringVoiceKeyLabel: String? = null,
    val autoNotifyOnCarBluetooth: Boolean = true,
    val speakHighAlertsAutomatically: Boolean = true,
    /** R10d: play the water drop before IDUCar speaks an alert. Default ON. */
    val waterDropSoundEnabled: Boolean = true,
    val enableSteeringDoubleTap: Boolean = true,
    val themeMode: IduCarThemeMode = IduCarThemeMode.AUTO,
    /** A3: palette source of the cockpit; default follows IDUPI's theme. */
    val paletteChoice: IduCarPaletteChoice = IduCarPaletteChoice.FOLLOW_IDUPI,
    /** Owner-added web apps for the projected Apps hub. */
    val customWebApps: List<CarWebApp> = emptyList(),
    /** Last chosen Web surface mode: true = full-screen immersive, false = cockpit chrome. */
    val immersiveWeb: Boolean = true,
    /** Immersive bubble edge (T4i); the vertical position is a 0..1 fraction. */
    val immersiveBubbleEdge: IduCarBubbleEdge = IduCarBubbleEdge.RIGHT,
    val immersiveBubbleYFraction: Float = IduCarBubbleGeometry.DEFAULT_Y_FRACTION,
    /** Owner-enabled ELM327 OBD2 adapter (A2). Connects only on visible surfaces. */
    val obdEnabled: Boolean = false,
    /** Bonded Bluetooth MAC of the chosen ELM327 adapter; null = none chosen. */
    val obdDeviceAddress: String? = null,
    /** A5: credit shown over the owner's imported 3D model (never bundled). */
    val carModelCreditAuthor: String = "",
    val carModelCreditLicense: String = "",
    /** A5: paint colour of the 3D car; the owner's Celerio is silver. */
    val carPaint: IduCarPaint = IduCarPaint.SILVER,
    val launcherModeEnabled: Boolean = false,
    val bridgeRole: IduCarBridgeRole = IduCarBridgeRole.STANDALONE,
    /** One-time 6-digit pairing PIN shown on PHONE_HOST until paired or rotated. */
    val bridgePin: String = "",
    /** 256-bit hex session token exchanged via HMAC pairing; never sent raw after pair. */
    val bridgeToken: String = "",
    /** Paired phone host IPv4 address used when [bridgeRole] is [IduCarBridgeRole.CAR_CLIENT]. */
    val bridgeHostIp: String = "",
    val bridgePort: Int = 8791,
)

/** Full local-first garage + IDUCar state persisted in app-private storage. */
@Serializable
data class VehicleGarageState(
    val vehicles: List<VehicleProfile> = emptyList(),
    val activeVehicleId: String? = null,
    val records: List<MaintenanceRecord> = emptyList(),
    val iduCarConfig: IduCarConfig = IduCarConfig(),
    /** R10b: drive currently being credited; null between drives. */
    val driveSession: DriveSessionProgress? = null,
    /** R10b: sub-kilometre remainder carried into the next drive. */
    val odometerRemainderKm: Double = 0.0,
    /** R10b: last committed drive, shown by the cockpit and the Vehículo tab. */
    val lastTrip: DriveTripSummary? = null,
) {
    val activeVehicle: VehicleProfile?
        get() = vehicles.firstOrNull { it.id == activeVehicleId } ?: vehicles.firstOrNull()

    fun recordsFor(vehicleId: String): List<MaintenanceRecord> =
        records.filter { it.vehicleId == vehicleId }
            .sortedWith(
                compareByDescending<MaintenanceRecord> { it.dateIso }
                    .thenByDescending { it.createdAtMillis }
            )
}
