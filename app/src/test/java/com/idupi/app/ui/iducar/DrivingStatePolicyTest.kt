package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Test

class DrivingStatePolicyTest {

    @Test
    fun `no signals means unknown`() {
        assertEquals(IduCarDrivingState.Unknown, DrivingStatePolicy.reduce(IduCarDrivingSignals()))
    }

    @Test
    fun `parking brake forces parked even when speed says moving`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(parkingBrakeEngaged = true, carSpeedKmh = 80f),
        )
        assertEquals(IduCarDrivingState.Parked, state)
    }

    @Test
    fun `park gear means parked`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(gear = IduCarGear.PARK, carSpeedKmh = 0f),
        )
        assertEquals(IduCarDrivingState.Parked, state)
    }

    @Test
    fun `car speed above the threshold means moving with that speed`() {
        val state = DrivingStatePolicy.reduce(IduCarDrivingSignals(carSpeedKmh = 42.4f))
        assertEquals(IduCarDrivingState.Moving(42), state)
    }

    @Test
    fun `exactly the threshold is not moving`() {
        val state = DrivingStatePolicy.reduce(IduCarDrivingSignals(carSpeedKmh = 5f))
        assertEquals(IduCarDrivingState.Unknown, state)
    }

    @Test
    fun `stale zero car speed stays unknown`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(gear = IduCarGear.DRIVE, carSpeedKmh = 0f),
        )
        assertEquals(IduCarDrivingState.Unknown, state)
    }

    @Test
    fun `gps speed is used when the car reports no speed`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(gear = IduCarGear.DRIVE, gpsSpeedKmh = 30f),
        )
        assertEquals(IduCarDrivingState.Moving(30), state)
    }

    @Test
    fun `car speed wins over gps speed when both are available`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(carSpeedKmh = 7f, gpsSpeedKmh = 50f),
        )
        assertEquals(IduCarDrivingState.Moving(7), state)
    }

    @Test
    fun `reverse gear still counts as moving`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(gear = IduCarGear.REVERSE, carSpeedKmh = 9f),
        )
        assertEquals(IduCarDrivingState.Moving(9), state)
    }

    @Test
    fun `invalid speed values are ignored`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(carSpeedKmh = Float.NaN, gpsSpeedKmh = -12f),
        )
        assertEquals(IduCarDrivingState.Unknown, state)
    }

    @Test
    fun `fractional speed is rounded to the nearest kmh`() {
        assertEquals(
            IduCarDrivingState.Moving(13),
            DrivingStatePolicy.reduce(IduCarDrivingSignals(carSpeedKmh = 12.6f)),
        )
        assertEquals(
            IduCarDrivingState.Moving(12),
            DrivingStatePolicy.reduce(IduCarDrivingSignals(carSpeedKmh = 12.4f)),
        )
    }

    @Test
    fun `unknown parking brake and unknown gear do not force parked`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(
                parkingBrakeEngaged = null,
                gear = IduCarGear.UNKNOWN,
                carSpeedKmh = 20f,
            ),
        )
        assertEquals(IduCarDrivingState.Moving(20), state)
    }

    @Test
    fun `unrestricted driving status without speed means parked`() {
        val state = DrivingStatePolicy.reduce(IduCarDrivingSignals(driveRestrictions = 0))
        assertEquals(IduCarDrivingState.Parked, state)
    }

    @Test
    fun `restricted driving status without speed means moving with unknown speed`() {
        val state = DrivingStatePolicy.reduce(IduCarDrivingSignals(driveRestrictions = 31))
        assertEquals(IduCarDrivingState.Moving(null), state)
    }

    @Test
    fun `a real speed wins over the driving status`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(driveRestrictions = 0, carSpeedKmh = 40f),
        )
        assertEquals(IduCarDrivingState.Moving(40), state)
    }

    @Test
    fun `parking brake wins over a restricted driving status`() {
        val state = DrivingStatePolicy.reduce(
            IduCarDrivingSignals(parkingBrakeEngaged = true, driveRestrictions = 31),
        )
        assertEquals(IduCarDrivingState.Parked, state)
    }

    @Test
    fun `car forbids video only when the no-video bit is set`() {
        assertEquals(null, DrivingStatePolicy.carForbidsVideo(IduCarDrivingSignals()))
        assertEquals(false, DrivingStatePolicy.carForbidsVideo(IduCarDrivingSignals(driveRestrictions = 0)))
        assertEquals(false, DrivingStatePolicy.carForbidsVideo(IduCarDrivingSignals(driveRestrictions = 2)))
        assertEquals(true, DrivingStatePolicy.carForbidsVideo(IduCarDrivingSignals(driveRestrictions = 31)))
    }
}
