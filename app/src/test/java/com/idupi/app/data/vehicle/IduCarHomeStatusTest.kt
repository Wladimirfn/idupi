package com.idupi.app.data.vehicle

import com.idupi.app.data.vehicle.obd.ObdErrorKind
import com.idupi.app.data.vehicle.obd.ObdState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarHomeStatusTest {

    private val vehicle = VehicleProfile(
        id = "veh-1",
        name = "Celerio",
        odometerKm = 10_000,
    )

    private fun input(
        speedKmh: Float? = 47f,
        source: IduCarSignalSource? = IduCarSignalSource.GPS,
        gps: Boolean = true,
        coolantC: Float? = null,
        voltageV: Float? = null,
        rpm: Float? = null,
        obdEnabled: Boolean = false,
        obdState: ObdState = ObdState.Off,
        records: List<MaintenanceRecord> = emptyList(),
        alerts: Int = 0,
        health: IduCarCarHealth = IduCarCarHealth(),
    ) = IduCarHomeInput(
        speedKmh = speedKmh,
        speedSource = source,
        gpsPermissionGranted = gps,
        coolantC = coolantC,
        voltageV = voltageV,
        rpm = rpm,
        obdEnabled = obdEnabled,
        obdState = obdState,
        vehicle = vehicle,
        records = records,
        todayIso = "2026-12-03",
        alertsCount = alerts,
        health = health,
    )

    @Test
    fun `the speed chip carries the value and source tag`() {
        val chip = IduCarHomeStatus.speed(input(speedKmh = 47f, source = IduCarSignalSource.OBD))
        assertEquals("speed", chip.id)
        assertEquals("47", chip.value)
        assertEquals("OBD", chip.tag)
        assertNull(chip.hint)
    }

    @Test
    fun `missing speed explains the GPS permission state`() {
        val noPermission = IduCarHomeStatus.speed(
            input(speedKmh = null, source = null, gps = false),
        )
        assertEquals("—", noPermission.value)
        assertNull(noPermission.tag)
        assertEquals("Activa la velocidad por GPS en el teléfono", noPermission.hint)

        val waiting = IduCarHomeStatus.speed(input(speedKmh = null, source = null, gps = true))
        assertEquals("Esperando GPS", waiting.hint)
    }

    @Test
    fun `alerts come first and turn amber only when there are some`() {
        val calm = IduCarHomeStatus.chips(input(alerts = 0))
        val alerting = IduCarHomeStatus.chips(input(alerts = 3))
        assertEquals("alerts", calm.first().id)
        assertEquals(IduCarChipTone.NEUTRAL, calm.first().tone)
        assertEquals("3", alerting.first().value)
        assertEquals(IduCarChipTone.WARN, alerting.first().tone)
    }

    @Test
    fun `OBD values and state appear only when OBD is enabled and connected`() {
        val on = IduCarHomeStatus.chips(
            input(
                coolantC = 88f,
                voltageV = 13.8f,
                rpm = 2100f,
                obdEnabled = true,
                obdState = ObdState.On("ELM327 v1.5", "A6"),
            ),
        )
        assertEquals("Conectado", on.first { it.id == "obd" }.value)
        assertEquals("88 °C", on.first { it.id == "coolant" }.value)
        assertEquals("13.8 V", on.first { it.id == "voltage" }.value)
        assertEquals("2100", on.first { it.id == "rpm" }.value)

        val off = IduCarHomeStatus.chips(input(coolantC = 88f, obdEnabled = false))
        assertTrue(off.none { it.id == "obd" || it.id == "coolant" })
    }

    @Test
    fun `hot coolant paints the chip red`() {
        val health = IduCarCarHealthPolicy.reduce(coolantC = 118f, voltageV = null, rpm = null, speedKmh = 0f)
        val chips = IduCarHomeStatus.chips(
            input(coolantC = 118f, obdEnabled = true, obdState = ObdState.On("v1.5", "6"), health = health),
        )
        assertEquals(IduCarChipTone.DANGER, chips.first { it.id == "coolant" }.tone)
    }

    @Test
    fun `maintenance shows the next target even before the due window`() {
        val record = MaintenanceRecord(
            id = "rec-1",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.OIL_CHANGE,
            title = "Cambio de aceite",
            dateIso = "2026-10-01",
            nextDueKm = 11_200,
        )
        val chip = IduCarHomeStatus.maintenanceChip(vehicle, listOf(record), "2026-12-03")!!
        assertEquals("Aceite", chip.label)
        assertEquals("en 1.200 km", chip.value)
        assertEquals(IduCarChipTone.OK, chip.tone)
    }

    @Test
    fun `a maintenance inside the due window is amber`() {
        val record = MaintenanceRecord(
            id = "rec-2",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.OIL_CHANGE,
            title = "Cambio de aceite",
            dateIso = "2026-10-01",
            nextDueKm = 10_900,
        )
        val chip = IduCarHomeStatus.maintenanceChip(vehicle, listOf(record), "2026-12-03")!!
        assertEquals("Aceite", chip.label)
        assertEquals("en 900 km", chip.value)
        assertEquals(IduCarChipTone.WARN, chip.tone)
    }

    @Test
    fun `a date target shows days`() {
        val record = MaintenanceRecord(
            id = "rec-3",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.INSPECTION,
            title = "Revisión técnica",
            dateIso = "2026-11-01",
            nextDueDateIso = "2026-12-15",
        )
        val chip = IduCarHomeStatus.maintenanceChip(vehicle, listOf(record), "2026-12-03")!!
        assertEquals("Revisión técnica", chip.label)
        assertEquals("12 días", chip.value)
        assertEquals(IduCarChipTone.WARN, chip.tone)
    }

    @Test
    fun `no due maintenance reports Al día`() {
        val chip = IduCarHomeStatus.maintenanceChip(vehicle, emptyList(), "2026-12-03")!!
        assertEquals("Mantención", chip.label)
        assertEquals("Al día", chip.value)
        assertEquals(IduCarChipTone.OK, chip.tone)
    }

    @Test
    fun `the next service is unknown without a schedule`() {
        assertNull(IduCarHomeStatus.nextServiceChip(vehicle, emptyList(), "2026-12-03"))
    }

    @Test
    fun `the next service exposes the km left for the car data row`() {
        val record = MaintenanceRecord(
            id = "rec-4",
            vehicleId = vehicle.id,
            category = MaintenanceCategory.OIL_CHANGE,
            title = "Cambio de aceite",
            dateIso = "2026-10-01",
            nextDueKm = 11_200,
        )
        val chip = IduCarHomeStatus.nextServiceChip(vehicle, listOf(record), "2026-12-03")!!
        assertEquals("en 1.200 km", chip.value)
    }

    @Test
    fun `km chip keeps the formatted odometer`() {
        val chips = IduCarHomeStatus.chips(input())
        assertEquals("10.000 km", chips.first { it.id == "km" }.value)
    }

    @Test
    fun `a MIL adds the engine chip`() {
        val health = IduCarCarHealthPolicy.reduce(null, null, null, 0f, milOn = true)
        val chips = IduCarHomeStatus.chips(input(health = health))
        assertEquals("Revisar", chips.first { it.id == "engine" }.value)
    }

    @Test
    fun `OBD error labels stay short but amber`() {
        val chips = IduCarHomeStatus.chips(
            input(obdEnabled = true, obdState = ObdState.Error(ObdErrorKind.CAR_SILENT)),
        )
        val obd = chips.first { it.id == "obd" }
        assertEquals("Error", obd.value)
        assertEquals(IduCarChipTone.WARN, obd.tone)
    }
}
