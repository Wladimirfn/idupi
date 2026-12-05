package com.idupi.app.data.vehicle

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleSpecSheetTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun entry(version: String): VehicleSpecCatalogEntry =
        VehicleSpecCatalog.entries().first { it.version == version }

    @Test
    fun `catalog ships the three Celerio versions with unique ids`() {
        val entries = VehicleSpecCatalog.entries()

        assertEquals(3, entries.size)
        assertEquals(3, entries.map { it.id }.toSet().size)
        assertEquals(setOf("5MT GL", "5MT GLX", "5AMT GLX"), entries.map { it.version }.toSet())
    }

    @Test
    fun `manual versions carry the 4,471 final drive and R14 tires`() {
        listOf("5MT GL", "5MT GLX").forEach { version ->
            val sheet = entry(version).sheet

            assertEquals("4,471", sheet.value(VehicleSpecKey.FINAL_DRIVE))
            assertEquals("0,718", sheet.value(VehicleSpecKey.GEAR_5))
            assertEquals("165/70 R14", sheet.value(VehicleSpecKey.TIRES))
            assertEquals("1.430 mm (R14)", sheet.value(VehicleSpecKey.FRONT_TRACK))
            assertEquals("1.440 mm (R14)", sheet.value(VehicleSpecKey.REAR_TRACK))
            assertEquals("Manual 5 velocidades", sheet.value(VehicleSpecKey.TRANSMISSION_TYPE))
        }
    }

    @Test
    fun `the AMT version carries its own ratios and 15 inch tires`() {
        val sheet = entry("5AMT GLX").sheet

        assertEquals("0,697", sheet.value(VehicleSpecKey.GEAR_5))
        assertEquals("4,406", sheet.value(VehicleSpecKey.FINAL_DRIVE))
        assertEquals("175/60 R15", sheet.value(VehicleSpecKey.TIRES))
        assertEquals("1.440 mm (R15)", sheet.value(VehicleSpecKey.FRONT_TRACK))
        assertEquals("1.450 mm (R15)", sheet.value(VehicleSpecKey.REAR_TRACK))
        assertEquals(
            "Automatizada (AMT) 5 velocidades",
            sheet.value(VehicleSpecKey.TRANSMISSION_TYPE),
        )
    }

    @Test
    fun `all versions share the factory Celerio values`() {
        VehicleSpecCatalog.entries().forEach { catalogEntry ->
            val sheet = catalogEntry.sheet

            assertEquals("Suzuki Celerio ${catalogEntry.version}", sheet.versionLabel)
            assertEquals(VehicleSpecSource.CATALOG, sheet.source)
            assertEquals("3.695 mm", sheet.value(VehicleSpecKey.LENGTH))
            assertEquals("1.655 mm", sheet.value(VehicleSpecKey.WIDTH))
            assertEquals("1.555 mm", sheet.value(VehicleSpecKey.HEIGHT))
            assertEquals("2.435 mm", sheet.value(VehicleSpecKey.WHEELBASE))
            assertEquals("170 mm", sheet.value(VehicleSpecKey.GROUND_CLEARANCE))
            assertEquals("4,7 m", sheet.value(VehicleSpecKey.TURNING_RADIUS))
            assertEquals("K10C Dual Jet", sheet.value(VehicleSpecKey.ENGINE_TYPE))
            assertEquals("12", sheet.value(VehicleSpecKey.VALVES))
            assertEquals("3", sheet.value(VehicleSpecKey.CYLINDERS))
            assertEquals("998 cc", sheet.value(VehicleSpecKey.DISPLACEMENT))
            assertEquals("73 x 79,5 mm", sheet.value(VehicleSpecKey.BORE_STROKE))
            assertEquals("11,5:1", sheet.value(VehicleSpecKey.COMPRESSION))
            assertEquals("65 hp / 5.500 rpm", sheet.value(VehicleSpecKey.MAX_POWER))
            assertEquals("89 Nm / 3.500 rpm", sheet.value(VehicleSpecKey.MAX_TORQUE))
            assertEquals("Inyección multipunto", sheet.value(VehicleSpecKey.FUEL_SYSTEM))
            assertEquals("3,545", sheet.value(VehicleSpecKey.GEAR_1))
            assertEquals("3,273", sheet.value(VehicleSpecKey.GEAR_REVERSE))
            assertEquals("Asistida", sheet.value(VehicleSpecKey.STEERING))
            assertEquals("32 L", sheet.value(VehicleSpecKey.FUEL_TANK))
            assertEquals("805 / 830 kg", sheet.value(VehicleSpecKey.CURB_WEIGHT))
            assertEquals("5", sheet.value(VehicleSpecKey.SEATS))
        }
    }

    @Test
    fun `GL ships wheel covers while GLX ships alloy wheels`() {
        assertEquals("Tapas de rueda", entry("5MT GL").sheet.value(VehicleSpecKey.WHEELS))
        assertEquals("Llantas de aleación", entry("5MT GLX").sheet.value(VehicleSpecKey.WHEELS))
        assertEquals("Llantas de aleación", entry("5AMT GLX").sheet.value(VehicleSpecKey.WHEELS))
    }

    @Test
    fun `matching ignores case and accents`() {
        assertEquals(3, VehicleSpecCatalog.matching("SUZUKI", "celério").size)
        assertEquals(3, VehicleSpecCatalog.matching("Suzuki", "Celerio").size)
        assertEquals(3, VehicleSpecCatalog.matching(" suz ", "").size)
        assertTrue(VehicleSpecCatalog.matching("Toyota", "Yaris").isEmpty())
        assertTrue(VehicleSpecCatalog.matching("", "").isEmpty())
    }

    @Test
    fun `byId finds a bundled entry`() {
        assertEquals(
            "Suzuki Celerio 5MT GL",
            VehicleSpecCatalog.byId("suzuki-celerio-5mt-gl")?.sheet?.versionLabel,
        )
        assertNull(VehicleSpecCatalog.byId("missing"))
    }

    @Test
    fun `bySection keeps section and key order and drops blank rows`() {
        val sheet = VehicleSpecSheet(
            values = mapOf(
                VehicleSpecKey.SEATS to "5",
                VehicleSpecKey.MAX_POWER to "65 hp",
                VehicleSpecKey.LENGTH to "3.695 mm",
                VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet",
                VehicleSpecKey.CYLINDERS to "   ",
            ),
        )

        val sections = sheet.bySection()

        assertEquals(
            listOf(
                VehicleSpecSection.DIMENSIONS,
                VehicleSpecSection.ENGINE,
                VehicleSpecSection.CAPACITIES,
            ),
            sections.map { it.first },
        )
        val engineKeys = sections.first { it.first == VehicleSpecSection.ENGINE }
            .second.map { it.first }
        assertEquals(listOf(VehicleSpecKey.ENGINE_TYPE, VehicleSpecKey.MAX_POWER), engineKeys)
        assertEquals("3.695 mm", sections.first().second.first().second)
    }

    @Test
    fun `blank sheets are empty and normalization drops blanks`() {
        assertTrue(VehicleSpecSheet().isEmpty)
        assertTrue(VehicleSpecSheet(versionLabel = "Suzuki Celerio 5MT GL").isEmpty)
        assertFalse(VehicleSpecSheet(values = mapOf(VehicleSpecKey.SEATS to "5")).isEmpty)

        val normalized = VehicleSpecSheet(
            versionLabel = "  Suzuki Celerio 5MT GL ",
            values = mapOf(
                VehicleSpecKey.SEATS to " 5 ",
                VehicleSpecKey.GEAR_6 to "   ",
            ),
        ).normalized()

        assertEquals("Suzuki Celerio 5MT GL", normalized.versionLabel)
        assertEquals(mapOf(VehicleSpecKey.SEATS to "5"), normalized.values)
    }

    @Test
    fun `spec sheets survive a JSON round trip`() {
        val original = VehicleProfile(
            id = "veh-1",
            name = "Mi Celerio",
            brand = "Suzuki",
            model = "Celerio",
            specs = entry("5MT GL").sheet,
        )

        val decoded = json.decodeFromString<VehicleProfile>(
            json.encodeToString(VehicleProfile.serializer(), original),
        )

        assertEquals(original, decoded)
        assertEquals("4,471", decoded.specs?.value(VehicleSpecKey.FINAL_DRIVE))
    }

    @Test
    fun `a garage state with specs survives a JSON round trip`() {
        val original = VehicleGarageState(
            vehicles = listOf(
                VehicleProfile(
                    id = "veh-1",
                    name = "Mi Celerio",
                    specs = entry("5AMT GLX").sheet,
                ),
            ),
            activeVehicleId = "veh-1",
        )

        val decoded = json.decodeFromString<VehicleGarageState>(
            json.encodeToString(VehicleGarageState.serializer(), original),
        )

        assertEquals(original, decoded)
    }

    @Test
    fun `legacy garage JSON without specs still decodes`() {
        val legacyProfile = """{"id":"veh-1","name":"Mi Celerio","brand":"Suzuki","model":"Celerio","odometerKm":24532}"""
        val profile = json.decodeFromString<VehicleProfile>(legacyProfile)

        assertNull(profile.specs)
        assertEquals("Mi Celerio", profile.name)

        val legacyState = """{"vehicles":[$legacyProfile],"activeVehicleId":"veh-1"}"""
        val state = json.decodeFromString<VehicleGarageState>(legacyState)

        assertNull(state.activeVehicle?.specs)
        assertEquals(24_532, state.activeVehicle?.odometerKm)
    }
}
