package com.idupi.app.data.vehicle

import kotlinx.serialization.Serializable

/**
 * R10e: sections of the owner's technical spec sheet, in display order.
 * The labels are the neutral-Spanish headings shown by the Vehículo tab.
 */
@Serializable
enum class VehicleSpecSection(val label: String) {
    DIMENSIONS("Dimensiones"),
    ENGINE("Motor"),
    TRANSMISSION("Transmisión"),
    CHASSIS("Chasis"),
    CAPACITIES("Capacidades"),
}

/**
 * R10e: every row a spec sheet can hold. The declaration order is the display
 * order inside [section]: the owner reads dimensions, engine, transmission,
 * chassis and capacities in the same order the factory sheet uses.
 */
@Serializable
enum class VehicleSpecKey(
    val section: VehicleSpecSection,
    val label: String,
) {
    // Dimensions
    LENGTH(VehicleSpecSection.DIMENSIONS, "Longitud total"),
    WIDTH(VehicleSpecSection.DIMENSIONS, "Ancho total"),
    HEIGHT(VehicleSpecSection.DIMENSIONS, "Altura total"),
    WHEELBASE(VehicleSpecSection.DIMENSIONS, "Distancia entre ejes"),
    FRONT_TRACK(VehicleSpecSection.DIMENSIONS, "Trocha delantera"),
    REAR_TRACK(VehicleSpecSection.DIMENSIONS, "Trocha trasera"),
    GROUND_CLEARANCE(VehicleSpecSection.DIMENSIONS, "Altura libre al suelo"),
    TURNING_RADIUS(VehicleSpecSection.DIMENSIONS, "Radio mínimo de giro"),
    CURB_WEIGHT(VehicleSpecSection.DIMENSIONS, "Peso en orden de marcha"),
    GROSS_WEIGHT(VehicleSpecSection.DIMENSIONS, "Peso bruto vehicular"),

    // Engine
    ENGINE_TYPE(VehicleSpecSection.ENGINE, "Tipo"),
    VALVES(VehicleSpecSection.ENGINE, "Número de válvulas"),
    CYLINDERS(VehicleSpecSection.ENGINE, "Número de cilindros"),
    DISPLACEMENT(VehicleSpecSection.ENGINE, "Cilindrada"),
    BORE_STROKE(VehicleSpecSection.ENGINE, "Diámetro x carrera"),
    COMPRESSION(VehicleSpecSection.ENGINE, "Relación de compresión"),
    MAX_POWER(VehicleSpecSection.ENGINE, "Potencia máxima"),
    MAX_TORQUE(VehicleSpecSection.ENGINE, "Torque máximo"),
    FUEL_SYSTEM(VehicleSpecSection.ENGINE, "Alimentación de combustible"),

    // Transmission
    TRANSMISSION_TYPE(VehicleSpecSection.TRANSMISSION, "Tipo"),
    GEAR_1(VehicleSpecSection.TRANSMISSION, "Relación 1ª"),
    GEAR_2(VehicleSpecSection.TRANSMISSION, "Relación 2ª"),
    GEAR_3(VehicleSpecSection.TRANSMISSION, "Relación 3ª"),
    GEAR_4(VehicleSpecSection.TRANSMISSION, "Relación 4ª"),
    GEAR_5(VehicleSpecSection.TRANSMISSION, "Relación 5ª"),
    GEAR_6(VehicleSpecSection.TRANSMISSION, "Relación 6ª"),
    GEAR_REVERSE(VehicleSpecSection.TRANSMISSION, "Relación reversa"),
    FINAL_DRIVE(VehicleSpecSection.TRANSMISSION, "Relación final"),

    // Chassis
    STEERING(VehicleSpecSection.CHASSIS, "Dirección"),
    FRONT_SUSPENSION(VehicleSpecSection.CHASSIS, "Suspensión delantera"),
    REAR_SUSPENSION(VehicleSpecSection.CHASSIS, "Suspensión trasera"),
    FRONT_BRAKES(VehicleSpecSection.CHASSIS, "Frenos delanteros"),
    REAR_BRAKES(VehicleSpecSection.CHASSIS, "Frenos traseros"),
    TIRES(VehicleSpecSection.CHASSIS, "Neumáticos"),
    WHEELS(VehicleSpecSection.CHASSIS, "Llantas"),

    // Capacities
    FUEL_TANK(VehicleSpecSection.CAPACITIES, "Estanque de combustible"),
    SEATS(VehicleSpecSection.CAPACITIES, "Asientos"),
}

/** R10e: where the current values came from, shown as a quiet card subtitle. */
@Serializable
enum class VehicleSpecSource {
    /** Loaded from [VehicleSpecCatalog] and, optionally, edited afterwards. */
    CATALOG,

    /** Typed or edited by the owner. */
    MANUAL,
}

/**
 * R10e: one vehicle's technical spec sheet.
 *
 * Rows are sparse: only known values are stored, so a catalog sheet and a
 * hand-filled sheet share the same shape. Every field has a default, which
 * keeps garage JSON written before R10e decodable.
 */
@Serializable
data class VehicleSpecSheet(
    /** Shown as the card header, e.g. "Suzuki Celerio 5MT GL". */
    val versionLabel: String = "",
    val source: VehicleSpecSource = VehicleSpecSource.MANUAL,
    val values: Map<VehicleSpecKey, String> = emptyMap(),
) {

    /** The trimmed value for [key], or an empty string when it is not set. */
    fun value(key: VehicleSpecKey): String = values[key]?.trim().orEmpty()

    /** True when no row carries a value; the card then shows its empty state. */
    val isEmpty: Boolean
        get() = values.values.all { it.isBlank() }

    /**
     * Sections in [VehicleSpecSection] order, each with its rows in
     * [VehicleSpecKey] order. Sections and rows whose value is blank are
     * omitted so the card never renders an empty label.
     */
    fun bySection(): List<Pair<VehicleSpecSection, List<Pair<VehicleSpecKey, String>>>> =
        VehicleSpecSection.entries.mapNotNull { section ->
            val rows = VehicleSpecKey.entries
                .filter { it.section == section }
                .mapNotNull { key ->
                    val text = value(key)
                    if (text.isEmpty()) null else key to text
                }
            if (rows.isEmpty()) null else section to rows
        }

    /** Trims every value and drops blank rows; used before persisting. */
    fun normalized(): VehicleSpecSheet = copy(
        versionLabel = versionLabel.trim(),
        values = values
            .mapValues { (_, text) -> text.trim() }
            .filterValues { it.isNotEmpty() },
    )
}
