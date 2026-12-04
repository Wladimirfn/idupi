package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarManeuverMappingTest {

    @Test
    fun `turns map every modifier`() {
        assertEquals(IduCarManeuver.LEFT, IduCarManeuverMapping.map("turn", "left", null))
        assertEquals(IduCarManeuver.SLIGHT_LEFT, IduCarManeuverMapping.map("turn", "slight left", null))
        assertEquals(IduCarManeuver.SHARP_LEFT, IduCarManeuverMapping.map("turn", "sharp left", null))
        assertEquals(IduCarManeuver.RIGHT, IduCarManeuverMapping.map("turn", "right", null))
        assertEquals(IduCarManeuver.SLIGHT_RIGHT, IduCarManeuverMapping.map("turn", "slight right", null))
        assertEquals(IduCarManeuver.SHARP_RIGHT, IduCarManeuverMapping.map("turn", "sharp right", null))
        assertEquals(IduCarManeuver.U_TURN, IduCarManeuverMapping.map("turn", "uturn", null))
        assertEquals(IduCarManeuver.STRAIGHT, IduCarManeuverMapping.map("turn", "straight", null))
    }

    @Test
    fun `continue and end of road follow the modifier`() {
        assertEquals(IduCarManeuver.LEFT, IduCarManeuverMapping.map("end of road", "left", null))
        assertEquals(IduCarManeuver.RIGHT, IduCarManeuverMapping.map("continue", "right", null))
        assertEquals(IduCarManeuver.STRAIGHT, IduCarManeuverMapping.map("continue", null, null))
    }

    @Test
    fun `roundabouts and rotaries keep the roundabout shape`() {
        assertEquals(IduCarManeuver.ROUNDABOUT, IduCarManeuverMapping.map("roundabout", null, 2))
        assertEquals(IduCarManeuver.ROUNDABOUT, IduCarManeuverMapping.map("rotary", null, 3))
        assertEquals(IduCarManeuver.ROUNDABOUT, IduCarManeuverMapping.map("roundabout turn", null, 1))
    }

    @Test
    fun `merge and forks`() {
        assertEquals(IduCarManeuver.MERGE, IduCarManeuverMapping.map("merge", "slight right", null))
        assertEquals(IduCarManeuver.FORK_LEFT, IduCarManeuverMapping.map("fork", "left", null))
        assertEquals(IduCarManeuver.FORK_LEFT, IduCarManeuverMapping.map("fork", "slight left", null))
        assertEquals(IduCarManeuver.FORK_RIGHT, IduCarManeuverMapping.map("fork", "right", null))
        assertEquals(IduCarManeuver.UNKNOWN, IduCarManeuverMapping.map("fork", "straight", null))
    }

    @Test
    fun `arrive wins over its modifier`() {
        assertEquals(IduCarManeuver.ARRIVE, IduCarManeuverMapping.map("arrive", "left", null))
        assertEquals(IduCarManeuver.ARRIVE, IduCarManeuverMapping.map("arrive", null, null))
    }

    @Test
    fun `unknown types and missing fields are unknown`() {
        assertEquals(IduCarManeuver.UNKNOWN, IduCarManeuverMapping.map("depart", null, null))
        assertEquals(IduCarManeuver.UNKNOWN, IduCarManeuverMapping.map(null, null, null))
        assertEquals(IduCarManeuver.UNKNOWN, IduCarManeuverMapping.map("turn", "off the cliff", null))
    }

    @Test
    fun `step overload reads the parsed fields`() {
        val step = IduCarRouteStep(
            latitude = -33.4,
            longitude = -70.6,
            type = "turn",
            modifier = "sharp right",
            exit = null,
            name = "Av. X",
            distanceMeters = 12.0,
        )
        assertEquals(IduCarManeuver.SHARP_RIGHT, IduCarManeuverMapping.map(step))
    }
}
