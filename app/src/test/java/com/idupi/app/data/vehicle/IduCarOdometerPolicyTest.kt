package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarOdometerPolicyTest {

    private val vehicle = VehicleProfile(id = "veh-1", name = "Celerio", odometerKm = 24_500)
    private val other = VehicleProfile(id = "veh-2", name = "Otro", odometerKm = 10)

    private fun state(
        odometerKm: Int = 24_500,
        remainderKm: Double = 0.0,
        lastTrip: DriveTripSummary? = null,
    ) = VehicleGarageState(
        vehicles = listOf(vehicle.copy(odometerKm = odometerKm), other),
        activeVehicleId = vehicle.id,
        odometerRemainderKm = remainderKm,
        lastTrip = lastTrip,
    )

    @Test
    fun `a checkpoint below one kilometre does not touch the odometer`() {
        val next = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", 0.8)

        assertEquals(24_500, next.activeVehicle?.odometerKm)
        assertNull(next.driveSession)
        assertEquals(0.0, next.odometerRemainderKm, 1e-9)
    }

    @Test
    fun `crossing one kilometre adds exactly one and keeps the fraction`() {
        val next = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", 1.3)

        assertEquals(24_501, next.vehicles.first { it.id == vehicle.id }.odometerKm)
        assertEquals("drive-1", next.driveSession?.sessionId)
        assertEquals(1.3, next.driveSession?.lastCumulativeKm ?: 0.0, 1e-9)
        assertEquals(0.3, next.odometerRemainderKm, 1e-9)
    }

    @Test
    fun `repeating the same checkpoint adds nothing`() {
        val first = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", 1.3)
        val second = IduCarOdometerPolicy.checkpoint(first, vehicle.id, "drive-1", 1.3)
        val third = IduCarOdometerPolicy.checkpoint(second, vehicle.id, "drive-1", 0.9)

        assertEquals(24_501, third.vehicles.first { it.id == vehicle.id }.odometerKm)
        assertEquals(first, second)
        assertEquals(first, third)
    }

    @Test
    fun `a crash between checkpoints loses less than a kilometre and never double counts`() {
        // The process dies after this checkpoint; the next session starts from
        // zero but the stored remainder and last cumulative survive.
        val crashed = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", 1.2)
        assertEquals(24_501, crashed.activeVehicle?.odometerKm)

        val newSession = IduCarOdometerPolicy.checkpoint(crashed, vehicle.id, "drive-2", 1.5)

        // 1.2 km lost its sub-kilometre fraction, and 1.5 km adds one more.
        assertEquals(24_502, newSession.activeVehicle?.odometerKm)
        assertEquals(0.7, newSession.odometerRemainderKm, 1e-9)
        assertEquals("drive-2", newSession.driveSession?.sessionId)
    }

    @Test
    fun `settle records the trip and keeps the remainder`() {
        val checked = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", 12.0)
        val settled = IduCarOdometerPolicy.settle(
            state = checked,
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 12.7,
            durationMillis = 24 * 60_000L,
            endedAtMillis = 1_000L,
        )

        assertEquals(24_512, settled.vehicles.first { it.id == vehicle.id }.odometerKm)
        assertNull(settled.driveSession)
        assertEquals(12.7, settled.lastTrip?.distanceKm ?: 0.0, 1e-9)
        assertEquals(24 * 60_000L, settled.lastTrip?.durationMillis)
        assertEquals(1_000L, settled.lastTrip?.endedAtMillis)
        assertEquals(vehicle.id, settled.lastTrip?.vehicleId)
        assertEquals(0.7, settled.odometerRemainderKm, 1e-9)
    }

    @Test
    fun `settle twice with the same session is a no-op`() {
        val settled = IduCarOdometerPolicy.settle(
            state = state(),
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 8.4,
            durationMillis = 10_000L,
            endedAtMillis = 2_000L,
        )
        val again = IduCarOdometerPolicy.settle(
            state = settled,
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 8.4,
            durationMillis = 10_000L,
            endedAtMillis = 3_000L,
        )

        assertEquals(24_508, settled.activeVehicle?.odometerKm)
        assertEquals(settled, again)
        assertEquals(2_000L, again.lastTrip?.endedAtMillis)
    }

    @Test
    fun `a trip below one hundred metres is ignored`() {
        val settled = IduCarOdometerPolicy.settle(
            state = state(remainderKm = 0.6),
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 0.05,
            durationMillis = 30_000L,
            endedAtMillis = 4_000L,
        )

        assertEquals(24_500, settled.activeVehicle?.odometerKm)
        assertNull(settled.lastTrip)
        assertNull(settled.driveSession)
        assertEquals(0.6, settled.odometerRemainderKm, 1e-9)
    }

    @Test
    fun `the remainder carries across drives`() {
        val first = IduCarOdometerPolicy.settle(
            state = state(remainderKm = 0.6),
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 0.3,
            durationMillis = 60_000L,
            endedAtMillis = 5_000L,
        )
        assertEquals(24_500, first.activeVehicle?.odometerKm)
        assertEquals(0.9, first.odometerRemainderKm, 1e-9)

        val second = IduCarOdometerPolicy.settle(
            state = first,
            vehicleId = vehicle.id,
            sessionId = "drive-2",
            cumulativeKm = 0.2,
            durationMillis = 60_000L,
            endedAtMillis = 6_000L,
        )
        assertEquals(24_501, second.activeVehicle?.odometerKm)
        assertEquals(0.1, second.odometerRemainderKm, 1e-9)
    }

    @Test
    fun `the owner's manual odometer edit is preserved`() {
        val edited = state(odometerKm = 30_000)
        val settled = IduCarOdometerPolicy.settle(
            state = edited,
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = 3.2,
            durationMillis = 10_000L,
            endedAtMillis = 7_000L,
        )

        assertEquals(30_003, settled.activeVehicle?.odometerKm)
    }

    @Test
    fun `a checkpoint is credited only to the named vehicle`() {
        val next = IduCarOdometerPolicy.checkpoint(state(), other.id, "drive-1", 4.0)

        assertEquals(24_500, next.vehicles.first { it.id == vehicle.id }.odometerKm)
        assertEquals(14, next.vehicles.first { it.id == other.id }.odometerKm)
        assertEquals(other.id, next.driveSession?.vehicleId)
        assertEquals(4.0, next.driveSession?.lastCumulativeKm ?: -1.0, 1e-9)
    }

    @Test
    fun `invalid values are ignored`() {
        val next = IduCarOdometerPolicy.checkpoint(state(), vehicle.id, "drive-1", Double.NaN)
        assertEquals(24_500, next.activeVehicle?.odometerKm)
        assertEquals(0.0, next.odometerRemainderKm, 1e-9)

        val negative = IduCarOdometerPolicy.settle(
            state = state(),
            vehicleId = vehicle.id,
            sessionId = "drive-1",
            cumulativeKm = -3.0,
            durationMillis = -5L,
            endedAtMillis = -1L,
        )
        assertNull(negative.lastTrip)
        assertEquals(state(), negative)
    }
}
