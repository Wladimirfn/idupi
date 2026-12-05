package com.idupi.app.data.vehicle

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleDocumentsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun fullDocuments() = VehicleDocuments(
        permit = VehiclePermitInfo(
            year = 2026,
            tasacionFiscalClp = 3_487_600L,
            permisoClp = 34_876L,
            permisoComputed = true,
            siiCode = "1234",
            updatedAtMillis = 1_765_000_000_000L,
        ),
        marketValue = VehicleMarketValue(
            minClp = 5_000_000L,
            maxClp = 6_200_000L,
            notes = "Rango referencial de avisos.",
            asOfIso = "2026-12-05",
            sources = listOf("https://www.chileautos.cl", "https://www.yapo.cl"),
            origin = VehicleDataOrigin.AGENT,
        ),
        maintenancePlan = VehicleMaintenancePlan(
            items = listOf(
                VehicleMaintenancePlanItem(km = 10_000, months = 12, items = "Aceite y filtros"),
                VehicleMaintenancePlanItem(km = 20_000, months = null, items = "Frenos"),
            ),
            notes = "Pauta del fabricante.",
            sources = listOf("https://www.suzuki.cl"),
            asOfIso = "2026-12-05",
            origin = VehicleDataOrigin.AGENT,
        ),
    )

    @Test
    fun `legacy profile JSON without documents decodes to the default block`() {
        val legacy = """{"id":"veh-1","name":"Mi Celerio","brand":"Suzuki","model":"Celerio","odometerKm":24532}"""

        val decoded = json.decodeFromString<VehicleProfile>(legacy)

        assertEquals(VehicleDocuments(), decoded.documents)
        assertNull(decoded.documents.permit)
        assertEquals(24_532, decoded.odometerKm)
    }

    @Test
    fun `legacy garage JSON without documents still decodes`() {
        val legacy = """
            {"vehicles":[{"id":"veh-1","name":"Mi Celerio","odometerKm":24532}],"activeVehicleId":"veh-1"}
        """.trimIndent()

        val state = json.decodeFromString<VehicleGarageState>(legacy)

        assertEquals(VehicleDocuments(), state.activeVehicle?.documents)
    }

    @Test
    fun `partial documents JSON relies on field defaults`() {
        val partial = """{"id":"veh-1","name":"Mi Celerio","documents":{}}"""

        val decoded = json.decodeFromString<VehicleProfile>(partial)

        assertEquals(VehicleDocuments(), decoded.documents)
    }

    @Test
    fun `documents survive a profile JSON round trip`() {
        val original = VehicleProfile(
            id = "veh-1",
            name = "Mi Celerio",
            brand = "Suzuki",
            model = "Celerio",
            year = 2023,
            documents = fullDocuments(),
        )

        val decoded = json.decodeFromString<VehicleProfile>(
            json.encodeToString(VehicleProfile.serializer(), original),
        )

        assertEquals(original, decoded)
        val permit = requireNotNull(decoded.documents.permit)
        assertEquals(3_487_600L, permit.tasacionFiscalClp)
        assertTrue(permit.permisoComputed)
        assertEquals(2, decoded.documents.marketValue?.sources?.size)
        assertEquals(2, decoded.documents.maintenancePlan?.items?.size)
    }

    @Test
    fun `documents survive a garage state JSON round trip`() {
        val original = VehicleGarageState(
            vehicles = listOf(
                VehicleProfile(id = "veh-1", name = "Mi Celerio", documents = fullDocuments()),
            ),
            activeVehicleId = "veh-1",
        )

        val decoded = json.decodeFromString<VehicleGarageState>(
            json.encodeToString(VehicleGarageState.serializer(), original),
        )

        assertEquals(original, decoded)
    }
}
