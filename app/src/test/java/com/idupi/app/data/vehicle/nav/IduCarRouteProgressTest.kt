package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarRouteProgressTest {

    // A straight eastbound line at a fixed latitude, roughly 93 m per 0.001°
    // of longitude at Santiago's latitude.
    private val latitude = -33.4500
    private val startLon = -70.7000
    private val step1Lon = -70.6900
    private val step2Lon = -70.6800
    private val arriveLon = -70.6700

    private fun steps(): List<IduCarRouteStep> = listOf(
        step(startLon, "depart", null),
        step(step1Lon, "turn", "left"),
        step(step2Lon, "turn", "right"),
        step(arriveLon, "arrive", null),
    )

    private fun step(lon: Double, type: String, modifier: String?): IduCarRouteStep =
        IduCarRouteStep(
            latitude = latitude,
            longitude = lon,
            type = type,
            modifier = modifier,
            exit = null,
            name = "Street $type",
            distanceMeters = 100.0,
        )

    private fun routePoints(): List<IduCarRoutePoint> = buildList {
        var lon = -70.7005
        while (lon <= -70.6695) {
            add(IduCarRoutePoint(latitude, lon))
            lon += 0.0005
        }
    }

    private fun progress(): IduCarRouteProgress = IduCarRouteProgress(steps(), routePoints())

    @Test
    fun `starts on the first real maneuver, skipping depart`() {
        val progress = progress()
        assertEquals(1, progress.stepIndex)

        val result = progress.update(latitude, startLon, 1_000L)
        assertEquals(IduCarManeuver.LEFT, result.maneuver)
        assertEquals(928, result.distanceMeters)
        assertFalse(result.offRoute)
    }

    @Test
    fun `advances when within 25 metres of the maneuver`() {
        val progress = progress()
        // 0.0003° ≈ 28 m: not there yet.
        val far = progress.update(latitude, step1Lon + 0.0003, 1_000L)
        assertEquals(IduCarManeuver.LEFT, far.maneuver)
        assertEquals(1, progress.stepIndex)

        // 0.0002° ≈ 19 m: the turn is reached.
        val near = progress.update(latitude, step1Lon + 0.0002, 2_000L)
        assertEquals(IduCarManeuver.RIGHT, near.maneuver)
        assertEquals(2, progress.stepIndex)
    }

    @Test
    fun `advances once a maneuver is passed while still on the route`() {
        val progress = progress()
        // Just past the midpoint between step 1 and step 2: the next maneuver
        // is now closer than the current one.
        val result = progress.update(latitude, -70.6849, 1_000L)
        assertEquals(2, progress.stepIndex)
        assertEquals(IduCarManeuver.RIGHT, result.maneuver)
        assertTrue((result.distanceMeters ?: 0) > 400)
    }

    @Test
    fun `does not advance off the route even when the next maneuver is closer`() {
        val progress = progress()
        // Between the two turns but 220 m north of the corridor.
        val result = progress.update(-33.4480, -70.6849, 1_000L)
        assertEquals(1, progress.stepIndex)
        assertEquals(IduCarManeuver.LEFT, result.maneuver)
    }

    @Test
    fun `three off-route fixes trigger one throttled reroute`() {
        val progress = progress()
        assertFalse(progress.update(-33.4480, -70.6850, 1_000L).offRoute)
        assertFalse(progress.update(-33.4480, -70.6850, 2_000L).offRoute)

        val third = progress.update(-33.4480, -70.6850, 3_000L)
        assertTrue(third.offRoute)
        assertTrue(third.shouldReroute)

        // Still off route, but inside the 30 s throttle window.
        val throttled = progress.update(-33.4480, -70.6850, 20_000L)
        assertTrue(throttled.offRoute)
        assertFalse(throttled.shouldReroute)

        val afterWindow = progress.update(-33.4480, -70.6850, 33_000L)
        assertTrue(afterWindow.offRoute)
        assertTrue(afterWindow.shouldReroute)
    }

    @Test
    fun `coming back to the route resets the off-route count`() {
        val progress = progress()
        progress.update(-33.4480, -70.6850, 1_000L)
        progress.update(-33.4480, -70.6850, 2_000L)
        val back = progress.update(latitude, -70.6880, 3_000L)
        assertFalse(back.offRoute)
        assertEquals(0, progress.consecutiveOffRouteFixes)
    }

    @Test
    fun `arrive is reported within 30 metres`() {
        val progress = IduCarRouteProgress(
            steps = listOf(step(startLon, "depart", null), step(arriveLon, "arrive", null)),
            routePoints = routePoints(),
        )
        assertEquals(1, progress.stepIndex)
        val result = progress.update(latitude, arriveLon + 0.0001, 1_000L)
        assertEquals(IduCarManeuver.ARRIVE, result.maneuver)
        assertTrue((result.distanceMeters ?: Int.MAX_VALUE) <= 30)
    }

    @Test
    fun `empty route yields no guidance`() {
        val progress = IduCarRouteProgress(emptyList(), emptyList())
        val result = progress.update(-33.45, -70.67, 1_000L)
        assertEquals(null, result.step)
        assertEquals(IduCarManeuver.UNKNOWN, result.maneuver)
        assertEquals(null, result.distanceMeters)
        assertFalse(result.offRoute)
    }
}
