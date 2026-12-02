package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleMaintenancePolicyTest {

    private val suzuki = VehicleProfile(
        id = "veh-suzuki",
        name = "Mi Suzuki",
        brand = "Suzuki",
        model = "Baleno",
        year = 2024,
        plate = "ABCD12",
        odometerKm = 49_400,
        headUnitCode = "77S2",
        bluetoothName = "SUZUKI_BT",
    )

    @Test
    fun `detects due soon and overdue maintenance by odometer and date`() {
        val records = listOf(
            MaintenanceRecord(
                id = "m1",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.OIL_CHANGE,
                title = "Cambio de aceite 5W-30",
                dateIso = "2026-06-01",
                odometerKm = 40_000,
                nextDueKm = 50_000, // 600 km away -> DUE_SOON
            ),
            MaintenanceRecord(
                id = "m2",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.INSPECTION,
                title = "Revisión técnica",
                dateIso = "2025-11-20",
                nextDueDateIso = "2026-11-20", // past 2026-12-02 -> OVERDUE
            ),
            MaintenanceRecord(
                id = "m3",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.TIRES,
                title = "Rotación neumáticos",
                dateIso = "2026-10-01",
                odometerKm = 48_000,
                nextDueKm = 58_000, // 8.600 km away -> OK
            ),
        )

        val reminders = VehicleMaintenancePolicy.computeReminders(suzuki, records, todayIso = "2026-12-02")
        assertEquals(2, reminders.size)
        assertEquals(MaintenanceStatus.OVERDUE, reminders[0].status)
        assertEquals("m2", reminders[0].record.id)
        assertEquals(MaintenanceStatus.DUE_SOON, reminders[1].status)
        assertEquals("m1", reminders[1].record.id)
        assertEquals(
            MaintenanceStatus.OVERDUE,
            VehicleMaintenancePolicy.overallStatus(suzuki, records, todayIso = "2026-12-02"),
        )
    }

    @Test
    fun `newer service in same category supersedes older overdue target`() {
        val records = listOf(
            MaintenanceRecord(
                id = "old-oil",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.OIL_CHANGE,
                title = "Cambio de aceite antiguo",
                dateIso = "2026-01-10",
                odometerKm = 30_000,
                nextDueKm = 40_000,
            ),
            MaintenanceRecord(
                id = "new-oil",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.OIL_CHANGE,
                title = "Cambio de aceite nuevo",
                dateIso = "2026-11-15",
                odometerKm = 49_000,
                nextDueKm = 59_000,
            ),
        )

        val reminders = VehicleMaintenancePolicy.computeReminders(suzuki, records, todayIso = "2026-12-02")
        assertTrue("newer oil change should clear old overdue alert", reminders.isEmpty())
    }

    @Test
    fun `builds natural spanish spoken vehicle briefing`() {
        val records = listOf(
            MaintenanceRecord(
                id = "m1",
                vehicleId = suzuki.id,
                category = MaintenanceCategory.OIL_CHANGE,
                title = "Cambio de aceite",
                dateIso = "2026-06-01",
                nextDueKm = 50_000,
            )
        )
        val script = VehicleMaintenancePolicy.buildVehicleSpokenBriefing(suzuki, records, "2026-12-02")
        assertTrue(script.contains("Mi Suzuki"))
        assertTrue(script.contains("49.400"))
        assertTrue(script.contains("Cambio de aceite"))

        val emptyScript = VehicleMaintenancePolicy.buildVehicleSpokenBriefing(null, emptyList(), "2026-12-02")
        assertTrue(emptyScript.contains("Todavía no tienes un vehículo registrado"))
    }

    @Test
    fun `matches learned steering key and standard voice keys`() {
        val config = IduCarConfig(steeringVoiceKeyCode = 288, steeringVoiceKeyLabel = "KEYCODE_CUSTOM")
        assertTrue(VehicleMaintenancePolicy.isSteeringVoiceTrigger(288, config))
        assertTrue(VehicleMaintenancePolicy.isSteeringVoiceTrigger(VehicleMaintenancePolicy.KEYCODE_VOICE_ASSIST, config))
        assertTrue(VehicleMaintenancePolicy.isSteeringVoiceTrigger(VehicleMaintenancePolicy.KEYCODE_HEADSETHOOK, config))
        assertFalse(VehicleMaintenancePolicy.isSteeringVoiceTrigger(24, config)) // Volume up
        assertFalse(VehicleMaintenancePolicy.isSteeringVoiceTrigger(0, config))
    }

    @Test
    fun `matches car bluetooth names strictly without reverse false positives`() {
        assertTrue(VehicleMaintenancePolicy.matchesCarBluetooth("SUZUKI_BT", suzuki))
        assertTrue(VehicleMaintenancePolicy.matchesCarBluetooth("suzuki_bt handsfree", suzuki))
        assertFalse(VehicleMaintenancePolicy.matchesCarBluetooth("SUZ", suzuki))
        assertFalse(VehicleMaintenancePolicy.matchesCarBluetooth("Galaxy Buds3", suzuki))
        assertFalse(VehicleMaintenancePolicy.matchesCarBluetooth(null, suzuki))
    }

    @Test
    fun `exact target odometer reports reached goal instead of zero overdue`() {
        val atTarget = suzuki.copy(odometerKm = 50_000)
        val records = listOf(
            MaintenanceRecord(
                id = "m1",
                vehicleId = atTarget.id,
                category = MaintenanceCategory.OIL_CHANGE,
                title = "Cambio de aceite",
                dateIso = "2026-06-01",
                nextDueKm = 50_000,
            )
        )
        val reminders = VehicleMaintenancePolicy.computeReminders(atTarget, records, "2026-12-02")
        assertEquals(1, reminders.size)
        assertEquals(MaintenanceStatus.OVERDUE, reminders[0].status)
        assertTrue(reminders[0].reason.contains("alcanzó la meta"))
    }
}
