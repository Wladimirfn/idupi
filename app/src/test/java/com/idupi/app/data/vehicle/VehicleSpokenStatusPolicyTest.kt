package com.idupi.app.data.vehicle

import java.time.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleSpokenStatusPolicyTest {

    private val vehicle = VehicleProfile(
        id = "veh-suzuki",
        name = "Mi Suzuki",
        brand = "Suzuki",
        model = "Celerio",
        year = 2024,
        plate = "ABCD12",
        odometerKm = 49_400,
        documents = VehicleDocuments(
            permit = VehiclePermitInfo(
                year = 2025,
                tasacionFiscalClp = 3_487_600L,
                permisoClp = 34_876L,
                permisoComputed = true,
            ),
        ),
    )

    private fun state(
        records: List<MaintenanceRecord> = emptyList(),
        lastTrip: DriveTripSummary? = null,
        active: VehicleProfile = vehicle,
    ): VehicleGarageState = VehicleGarageState(
        vehicles = listOf(active),
        activeVehicleId = active.id,
        records = records,
        lastTrip = lastTrip,
    )

    private fun oilRecord(nextDueKm: Int? = null, nextDueDateIso: String = ""): MaintenanceRecord =
        MaintenanceRecord(
            id = "oil",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.OIL_CHANGE,
            title = "Cambio de aceite",
            dateIso = "2026-10-01",
            odometerKm = 45_000,
            nextDueKm = nextDueKm,
            nextDueDateIso = nextDueDateIso,
        )

    private fun healthyLive(): VehicleLiveSnapshot = VehicleLiveSnapshot(
        coolantC = 88f,
        batteryV = 13.8f,
        rpm = 900f,
        speedKmh = 60f,
    )

    @Test
    fun `full state speaks name odometer health maintenance service and last trip`() {
        val script = VehicleSpokenStatusPolicy.build(
            state = state(
                records = listOf(oilRecord(nextDueKm = 50_500)),
                lastTrip = DriveTripSummary(
                    sessionId = "drive-1",
                    vehicleId = vehicle.id,
                    distanceKm = 12.34,
                    durationMillis = 25 * 60_000L,
                    endedAtMillis = 1_700_000_000_000L,
                ),
            ),
            today = LocalDate.of(2026, 6, 15),
            live = healthyLive(),
        )

        assertTrue(script, script.contains("Mi Suzuki marca 49.400 kilómetros."))
        assertTrue(script, script.contains("El motor se ve bien."))
        assertTrue(script, script.contains("Tus mantenciones están al día."))
        assertTrue(script, script.contains("Próximo servicio: Cambio de aceite a los 1.100 kilómetros."))
        assertTrue(script, script.contains("Último viaje: 12,3 kilómetros en 25 minutos."))
        assertFalse(script, script.contains("permiso"))
    }

    @Test
    fun `last trip duration uses singular units when needed`() {
        val oneHour = VehicleSpokenStatusPolicy.build(
            state = state(
                lastTrip = DriveTripSummary(
                    sessionId = "drive-1",
                    vehicleId = vehicle.id,
                    distanceKm = 30.0,
                    durationMillis = 65 * 60_000L,
                    endedAtMillis = 1_700_000_000_000L,
                ),
            ),
            today = LocalDate.of(2026, 6, 15),
            live = null,
        )
        assertTrue(oneHour, oneHour.contains("Último viaje: 30,0 kilómetros en 1 hora 5 minutos."))

        val oneMinute = VehicleSpokenStatusPolicy.build(
            state = state(
                lastTrip = DriveTripSummary(
                    sessionId = "drive-1",
                    vehicleId = vehicle.id,
                    distanceKm = 0.4,
                    durationMillis = 60_000L,
                    endedAtMillis = 1_700_000_000_000L,
                ),
            ),
            today = LocalDate.of(2026, 6, 15),
            live = null,
        )
        assertTrue(oneMinute, oneMinute.contains("Último viaje: 400 metros en 1 minuto."))
    }

    @Test
    fun `no vehicle returns the existing setup invitation`() {
        val script = VehicleSpokenStatusPolicy.build(
            state = VehicleGarageState(),
            today = LocalDate.of(2026, 2, 10),
            live = healthyLive(),
        )
        assertTrue(script, script.contains("Todavía no tienes un vehículo registrado"))
    }

    @Test
    fun `overdue maintenance is announced and drops the informational last trip`() {
        val tires = MaintenanceRecord(
            id = "tyres",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.TIRES,
            title = "Rotación de neumáticos",
            dateIso = "2026-09-01",
            odometerKm = 48_000,
            nextDueKm = 70_000,
        )
        val script = VehicleSpokenStatusPolicy.build(
            state = state(
                records = listOf(oilRecord(nextDueKm = 40_000), tires),
                lastTrip = DriveTripSummary(
                    sessionId = "drive-1",
                    vehicleId = vehicle.id,
                    distanceKm = 5.0,
                    durationMillis = 10 * 60_000L,
                    endedAtMillis = 1_700_000_000_000L,
                ),
            ),
            today = LocalDate.of(2026, 2, 10),
            live = healthyLive(),
        )

        assertTrue(script, script.contains("mantención vencida"))
        assertTrue(script, script.contains("Cambio de aceite"))
        assertTrue(script, script.contains("permiso de circulación"))
        assertTrue(script, script.contains("34.876 pesos"))
        // Six sections compete; the least actionable one (last trip) is the
        // one the five-sentence cap drops.
        assertFalse(script, script.contains("Último viaje"))
        assertTrue(script, script.contains("Próximo servicio"))
    }

    @Test
    fun `permit hint appears in february but not in june`() {
        val february = VehicleSpokenStatusPolicy.build(
            state = state(),
            today = LocalDate.of(2026, 2, 10),
            live = null,
        )
        assertTrue(
            february,
            february.contains("Recuerda pagar el permiso de circulación antes del 31 de marzo"),
        )
        assertTrue(february, february.contains("34.876 pesos"))

        val june = VehicleSpokenStatusPolicy.build(
            state = state(),
            today = LocalDate.of(2026, 6, 15),
            live = null,
        )
        assertFalse(june, june.contains("permiso de circulación"))
    }

    @Test
    fun `missing permit still earns the hint without an amount`() {
        val noPermit = vehicle.copy(documents = VehicleDocuments())
        val script = VehicleSpokenStatusPolicy.build(
            state = state(active = noPermit),
            today = LocalDate.of(2026, 3, 31),
            live = null,
        )
        assertTrue(script, script.contains("antes del 31 de marzo."))
        assertFalse(script, script.contains("pesos"))
    }

    @Test
    fun `no live data skips the health sentence`() {
        val script = VehicleSpokenStatusPolicy.build(
            state = state(),
            today = LocalDate.of(2026, 6, 15),
            live = null,
        )
        assertFalse(script, script.contains("motor"))
        assertFalse(script, script.contains("batería"))
        assertFalse(script, script.contains("refrigerante"))
    }

    @Test
    fun `five sentence cap protects the permiso hint`() {
        val tires = MaintenanceRecord(
            id = "tyres",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.TIRES,
            title = "Rotación de neumáticos",
            dateIso = "2026-09-01",
            odometerKm = 48_000,
            nextDueKm = 70_000,
        )
        val script = VehicleSpokenStatusPolicy.build(
            state = state(
                records = listOf(oilRecord(nextDueKm = 40_000), tires),
                lastTrip = DriveTripSummary(
                    sessionId = "drive-1",
                    vehicleId = vehicle.id,
                    distanceKm = 5.0,
                    durationMillis = 10 * 60_000L,
                    endedAtMillis = 1_700_000_000_000L,
                ),
            ),
            today = LocalDate.of(2026, 2, 10),
            live = VehicleLiveSnapshot(coolantC = 118f, batteryV = 10.5f, rpm = 900f),
        )

        assertTrue(
            "briefing exceeds five sentences: $script",
            script.split(". ").size <= VehicleSpokenStatusPolicy.MAX_SENTENCES,
        )
        assertTrue(script, script.contains("permiso de circulación"))
        assertFalse(script, script.contains("Último viaje"))
        assertFalse(script, script.contains("Próximo servicio"))
    }

    @Test
    fun `live warning uses the existing health thresholds`() {
        val script = VehicleSpokenStatusPolicy.build(
            state = state(),
            today = LocalDate.of(2026, 6, 15),
            live = VehicleLiveSnapshot(coolantC = 118f, batteryV = 10.5f, rpm = 900f),
        )
        assertTrue(script, script.contains("muy caliente"))
        assertTrue(script, script.contains("118 grados"))
        assertTrue(script, script.contains("La batería está baja: 10,5 voltios."))
    }

    @Test
    fun `an existing permit for the current year removes the seasonal hint`() {
        val paid = vehicle.copy(
            documents = VehicleDocuments(
                permit = VehiclePermitInfo(year = 2026, permisoClp = 34_876L),
            ),
        )
        val script = VehicleSpokenStatusPolicy.build(
            state = state(active = paid),
            today = LocalDate.of(2026, 2, 10),
            live = null,
        )
        assertFalse(script, script.contains("permiso de circulación"))
    }
}
