package com.idupi.app.data.vehicle

import java.text.Normalizer
import java.util.Locale

/**
 * R10e: one factory version the owner can load into a vehicle's spec sheet.
 * [years] is the market/period label shown under the name in the catalog
 * dialog; [sheet] already carries the display label and CATALOG source.
 */
data class VehicleSpecCatalogEntry(
    val id: String,
    val brand: String,
    val model: String,
    val version: String,
    val years: String,
    val sheet: VehicleSpecSheet,
)

/**
 * R10e: bundled factory spec sheets.
 *
 * Only the Suzuki Celerio sold in Chile from 2021 ships today, in its three
 * local versions, using the figures published for that market. Add future
 * models to [ENTRIES]; nothing else in the app needs to change.
 */
object VehicleSpecCatalog {

    /** Every bundled version, in stable order. */
    fun entries(): List<VehicleSpecCatalogEntry> = ENTRIES

    /**
     * Entries whose brand and model contain [brand] and [model], ignoring
     * case and accents, so "celério" still finds "Celerio". A blank query
     * matches nothing; the catalog dialog then lists every entry as "others".
     */
    fun matching(brand: String, model: String): List<VehicleSpecCatalogEntry> {
        val needleBrand = normalize(brand)
        val needleModel = normalize(model)
        if (needleBrand.isEmpty() && needleModel.isEmpty()) return emptyList()
        return ENTRIES.filter { entry ->
            val brandMatches = needleBrand.isEmpty() ||
                normalize(entry.brand).contains(needleBrand)
            val modelMatches = needleModel.isEmpty() ||
                normalize(entry.model).contains(needleModel)
            brandMatches && modelMatches
        }
    }

    /** The entry with [id], or null when it is not bundled. */
    fun byId(id: String): VehicleSpecCatalogEntry? = ENTRIES.firstOrNull { it.id == id }

    private val COMBINING_MARKS = Regex("\\p{M}+")

    private fun normalize(text: String): String = Normalizer
        .normalize(text.trim(), Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .lowercase(Locale.ROOT)

    private const val BRAND = "Suzuki"
    private const val MODEL = "Celerio"
    private const val YEARS = "Chile 2021+"

    /** Values shared by every Celerio version sold in Chile. */
    private val CELERIO_COMMON: Map<VehicleSpecKey, String> = mapOf(
        VehicleSpecKey.LENGTH to "3.695 mm",
        VehicleSpecKey.WIDTH to "1.655 mm",
        VehicleSpecKey.HEIGHT to "1.555 mm",
        VehicleSpecKey.WHEELBASE to "2.435 mm",
        VehicleSpecKey.GROUND_CLEARANCE to "170 mm",
        VehicleSpecKey.TURNING_RADIUS to "4,7 m",
        VehicleSpecKey.CURB_WEIGHT to "805 / 830 kg",
        VehicleSpecKey.GROSS_WEIGHT to "1.260 kg",
        VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet",
        VehicleSpecKey.VALVES to "12",
        VehicleSpecKey.CYLINDERS to "3",
        VehicleSpecKey.DISPLACEMENT to "998 cc",
        VehicleSpecKey.BORE_STROKE to "73 x 79,5 mm",
        VehicleSpecKey.COMPRESSION to "11,5:1",
        VehicleSpecKey.MAX_POWER to "65 hp / 5.500 rpm",
        VehicleSpecKey.MAX_TORQUE to "89 Nm / 3.500 rpm",
        VehicleSpecKey.FUEL_SYSTEM to "Inyección multipunto",
        VehicleSpecKey.GEAR_1 to "3,545",
        VehicleSpecKey.GEAR_2 to "1,864",
        VehicleSpecKey.GEAR_3 to "1,240",
        VehicleSpecKey.GEAR_4 to "0,906",
        VehicleSpecKey.GEAR_REVERSE to "3,273",
        VehicleSpecKey.STEERING to "Asistida",
        VehicleSpecKey.FRONT_SUSPENSION to "McPherson independiente",
        VehicleSpecKey.REAR_SUSPENSION to "Barra de torsión",
        VehicleSpecKey.FRONT_BRAKES to "Disco",
        VehicleSpecKey.REAR_BRAKES to "Tambor y zapata",
        VehicleSpecKey.FUEL_TANK to "32 L",
        VehicleSpecKey.SEATS to "5",
    )

    private fun celerio(
        id: String,
        version: String,
        frontTrack: String,
        rearTrack: String,
        transmission: String,
        gear5: String,
        finalDrive: String,
        tires: String,
        wheels: String,
    ): VehicleSpecCatalogEntry = VehicleSpecCatalogEntry(
        id = id,
        brand = BRAND,
        model = MODEL,
        version = version,
        years = YEARS,
        sheet = VehicleSpecSheet(
            versionLabel = "$BRAND $MODEL $version",
            source = VehicleSpecSource.CATALOG,
            values = CELERIO_COMMON + mapOf(
                VehicleSpecKey.FRONT_TRACK to frontTrack,
                VehicleSpecKey.REAR_TRACK to rearTrack,
                VehicleSpecKey.TRANSMISSION_TYPE to transmission,
                VehicleSpecKey.GEAR_5 to gear5,
                VehicleSpecKey.FINAL_DRIVE to finalDrive,
                VehicleSpecKey.TIRES to tires,
                VehicleSpecKey.WHEELS to wheels,
            ),
        ),
    )

    private val ENTRIES: List<VehicleSpecCatalogEntry> = listOf(
        celerio(
            id = "suzuki-celerio-5mt-gl",
            version = "5MT GL",
            frontTrack = "1.430 mm (R14)",
            rearTrack = "1.440 mm (R14)",
            transmission = "Manual 5 velocidades",
            gear5 = "0,718",
            finalDrive = "4,471",
            tires = "165/70 R14",
            wheels = "Tapas de rueda",
        ),
        celerio(
            id = "suzuki-celerio-5mt-glx",
            version = "5MT GLX",
            frontTrack = "1.430 mm (R14)",
            rearTrack = "1.440 mm (R14)",
            transmission = "Manual 5 velocidades",
            gear5 = "0,718",
            finalDrive = "4,471",
            tires = "165/70 R14",
            wheels = "Llantas de aleación",
        ),
        celerio(
            id = "suzuki-celerio-5amt-glx",
            version = "5AMT GLX",
            frontTrack = "1.440 mm (R15)",
            rearTrack = "1.450 mm (R15)",
            transmission = "Automatizada (AMT) 5 velocidades",
            gear5 = "0,697",
            finalDrive = "4,406",
            tires = "175/60 R15",
            wheels = "Llantas de aleación",
        ),
    )
}
