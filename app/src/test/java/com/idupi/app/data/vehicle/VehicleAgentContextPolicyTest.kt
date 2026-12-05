package com.idupi.app.data.vehicle

import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleAgentContextPolicyTest {

    private val today = "2026-12-05"

    private fun vehicle(
        name: String = "Mi Celerio",
        odometerKm: Int = 24_532,
    ) = VehicleProfile(
        id = "veh-1",
        name = name,
        brand = "Suzuki",
        model = "Celerio",
        year = 2023,
        plate = "ABCD12",
        odometerKm = odometerKm,
    )

    private fun oilRecord(
        title: String = "Cambio de aceite",
        nextDueKm: Int? = 25_232,
    ) = MaintenanceRecord(
        id = "mnt-1",
        vehicleId = "veh-1",
        category = MaintenanceCategory.OIL_CHANGE,
        title = title,
        dateIso = "2026-10-01",
        nextDueKm = nextDueKm,
    )

    @Test
    fun `full summary carries identity, odometer, trip, service and open alerts`() {
        val tripEnd = Instant.parse("2026-12-05T18:30:00Z").toEpochMilli()
        val state = VehicleGarageState(
            vehicles = listOf(vehicle()),
            activeVehicleId = "veh-1",
            records = listOf(oilRecord()),
            lastTrip = DriveTripSummary(
                sessionId = "drive-1",
                vehicleId = "veh-1",
                distanceKm = 12.4,
                durationMillis = 25 * 60_000L,
                endedAtMillis = tripEnd,
            ),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(text, text.contains("Mi Celerio"))
        assertTrue(text, text.contains("Suzuki Celerio 2023"))
        assertTrue(text, text.contains("Odómetro: 24.532 km"))
        assertTrue(text, text.contains("Último viaje: 12,4 km en 25 min, 05-12-2026 18:30"))
        assertTrue(text, text.contains("Próximo servicio: Aceite, en 700 km"))
        assertTrue(text, text.contains("Alertas de mantención abiertas: Cambio de aceite"))
    }

    @Test
    fun `missing optional data is omitted instead of rendered empty`() {
        val state = VehicleGarageState(
            vehicles = listOf(vehicle(odometerKm = 0)),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(text.contains("Auto:"))
        assertFalse(text.contains("Odómetro:"))
        assertFalse(text.contains("Último viaje:"))
        assertFalse(text.contains("Próximo servicio:"))
        assertFalse(text.contains("Alertas de mantención"))
        assertFalse(text.contains("Permiso 20"))
        assertFalse(text.contains("Valor comercial"))
    }

    @Test
    fun `no active vehicle produces no context`() {
        assertEquals("", VehicleAgentContextPolicy.build(VehicleGarageState(), today))
    }

    @Test
    fun `plate and trip of another vehicle never reach the summary`() {
        val state = VehicleGarageState(
            vehicles = listOf(vehicle()),
            activeVehicleId = "veh-1",
            lastTrip = DriveTripSummary(
                sessionId = "drive-2",
                vehicleId = "veh-other",
                distanceKm = 9.0,
                durationMillis = 10 * 60_000L,
                endedAtMillis = Instant.parse("2026-12-05T18:30:00Z").toEpochMilli(),
            ),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertFalse(text.contains("ABCD12"))
        assertFalse(text.contains("Último viaje:"))
    }

    @Test
    fun `alerts are limited to three short titles`() {
        val records = listOf(
            oilRecord(title = "Alerta uno", nextDueKm = 25_000),
            MaintenanceRecord(
                id = "mnt-2",
                vehicleId = "veh-1",
                category = MaintenanceCategory.BRAKES,
                title = "Alerta dos",
                dateIso = "2026-10-01",
                nextDueKm = 25_000,
            ),
            MaintenanceRecord(
                id = "mnt-3",
                vehicleId = "veh-1",
                category = MaintenanceCategory.TIRES,
                title = "Alerta tres",
                dateIso = "2026-10-01",
                nextDueKm = 25_000,
            ),
            MaintenanceRecord(
                id = "mnt-4",
                vehicleId = "veh-1",
                category = MaintenanceCategory.BATTERY,
                title = "Alerta cuatro",
                dateIso = "2026-10-01",
                nextDueKm = 25_000,
            ),
        )
        val state = VehicleGarageState(
            vehicles = listOf(vehicle()),
            activeVehicleId = "veh-1",
            records = records,
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(text.contains("Alerta uno"))
        assertFalse(text.contains("Alerta cuatro"))
    }

    @Test
    fun `long names and titles stay within the character budget`() {
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle(name = "N".repeat(300)).copy(model = "M".repeat(200)),
            ),
            activeVehicleId = "veh-1",
            records = listOf(oilRecord(title = "T".repeat(400), nextDueKm = 25_000)),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue("summary must be bounded", text.length <= VehicleAgentContextPolicy.MAX_CHARS)
    }

    @Test
    fun `no trip when the last trip is sub-kilometre noise`() {
        val state = VehicleGarageState(
            vehicles = listOf(vehicle()),
            activeVehicleId = "veh-1",
            lastTrip = DriveTripSummary(
                sessionId = "drive-3",
                vehicleId = "veh-1",
                distanceKm = 0.05,
                durationMillis = 30_000L,
                endedAtMillis = Instant.parse("2026-12-05T18:30:00Z").toEpochMilli(),
            ),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertFalse(text.contains("Último viaje:"))
    }

    private fun celerioSheet(): VehicleSpecSheet =
        requireNotNull(VehicleSpecCatalog.byId("suzuki-celerio-5mt-gl")).sheet

    @Test
    fun `spec sheet line follows the odometer and carries only present values`() {
        val state = VehicleGarageState(
            vehicles = listOf(vehicle().copy(specs = celerioSheet())),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        val expected = "Ficha: Suzuki Celerio 5MT GL; " +
            "motor K10C Dual Jet 998 cc, 3 cilindros; " +
            "65 hp / 5.500 rpm; " +
            "89 Nm / 3.500 rpm; " +
            "Manual 5 velocidades, relación final 4,471; " +
            "neumáticos 165/70 R14; " +
            "estanque 32 L; " +
            "peso 805 / 830 kg."
        assertTrue(text, text.contains(expected))
        assertTrue(text, text.indexOf("Odómetro:") < text.indexOf("Ficha:"))
    }

    @Test
    fun `partial spec sheet renders only the values it has`() {
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle().copy(
                    specs = VehicleSpecSheet(
                        values = mapOf(VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet"),
                    ),
                ),
            ),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(text, text.contains("Ficha: motor K10C Dual Jet."))
        assertFalse(text.contains("cilindros"))
        assertFalse(text.contains("neumáticos"))
    }

    @Test
    fun `a blank spec sheet adds no line`() {
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle().copy(specs = VehicleSpecSheet(versionLabel = "Suzuki Celerio 5MT GL")),
            ),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertFalse(text.contains("Ficha:"))
    }

    @Test
    fun `a full spec sheet keeps the summary within the character budget`() {
        val values = VehicleSpecKey.entries.associateWith { "V".repeat(80) }
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle().copy(
                    specs = VehicleSpecSheet(
                        versionLabel = "S".repeat(120),
                        values = values,
                    ),
                ),
            ),
            activeVehicleId = "veh-1",
            records = listOf(oilRecord(title = "T".repeat(400), nextDueKm = 25_000)),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue("summary must be bounded", text.length <= VehicleAgentContextPolicy.MAX_CHARS)
    }

    @Test
    fun `permit and market lines follow the spec line`() {
        val car = vehicle().copy(
            specs = celerioSheet(),
            documents = VehicleDocuments(
                permit = VehiclePermitInfo(
                    year = 2026,
                    tasacionFiscalClp = 3_487_600L,
                    permisoClp = 34_876L,
                    permisoComputed = true,
                    updatedAtMillis = 1L,
                ),
                marketValue = VehicleMarketValue(
                    minClp = 5_000_000L,
                    maxClp = 6_200_000L,
                    asOfIso = "2026-12-05",
                    origin = VehicleDataOrigin.AGENT,
                ),
            ),
        )
        val state = VehicleGarageState(
            vehicles = listOf(car),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(
            text,
            text.contains("Permiso 2026: tasación fiscal \$3.487.600, permiso \$34.876."),
        )
        assertTrue(
            text,
            text.contains(
                "Valor comercial referencial: \$5.000.000 – \$6.200.000 (2026-12-05).",
            ),
        )
        assertTrue(text.indexOf("Ficha:") < text.indexOf("Permiso 2026:"))
        assertTrue(
            text.indexOf("Permiso 2026:") < text.indexOf("Valor comercial referencial:"),
        )
    }

    @Test
    fun `a single market bound and no date still render one value`() {
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle().copy(
                    documents = VehicleDocuments(
                        marketValue = VehicleMarketValue(minClp = null, maxClp = 6_200_000L),
                    ),
                ),
            ),
            activeVehicleId = "veh-1",
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue(
            text,
            text.contains("Valor comercial referencial: \$6.200.000."),
        )
    }

    @Test
    fun `documents keep the summary within the character budget`() {
        val values = VehicleSpecKey.entries.associateWith { "V".repeat(80) }
        val state = VehicleGarageState(
            vehicles = listOf(
                vehicle().copy(
                    specs = VehicleSpecSheet(versionLabel = "S".repeat(120), values = values),
                    documents = VehicleDocuments(
                        permit = VehiclePermitInfo(
                            year = 2026,
                            tasacionFiscalClp = 9_999_999_999L,
                            permisoClp = 999_999_999L,
                            permisoComputed = true,
                        ),
                        marketValue = VehicleMarketValue(
                            minClp = 1_000_000L,
                            maxClp = 99_999_999L,
                            asOfIso = "2026-12-05",
                        ),
                    ),
                ),
            ),
            activeVehicleId = "veh-1",
            records = listOf(oilRecord(title = "T".repeat(400), nextDueKm = 25_000)),
        )

        val text = VehicleAgentContextPolicy.build(state, today, ZoneId.of("UTC"))

        assertTrue("summary must be bounded", text.length <= VehicleAgentContextPolicy.MAX_CHARS)
    }
}
