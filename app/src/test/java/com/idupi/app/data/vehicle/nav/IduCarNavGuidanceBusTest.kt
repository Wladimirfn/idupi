package com.idupi.app.data.vehicle.nav

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class IduCarNavGuidanceBusTest {

    private fun turn(source: IduCarNavSource, at: Long, meters: Int = 100) = IduCarNextTurn(
        maneuver = IduCarManeuver.LEFT,
        distanceMeters = meters,
        street = "Av. Angelmó",
        source = source,
        updatedElapsedMillis = at,
    )

    @Before
    fun setUp() = IduCarNavGuidanceBus.resetForTest()

    @After
    fun tearDown() = IduCarNavGuidanceBus.resetForTest()

    @Test
    fun `a fresh app reading wins over the own route`() {
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.IDUCAR_ROUTE, at = 1_000))
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.WAZE, at = 2_000))

        assertEquals(IduCarNavSource.WAZE, IduCarNavGuidanceBus.current.value?.source)
    }

    @Test
    fun `a stale app reading falls back to the own route`() {
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.WAZE, at = 1_000))
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.IDUCAR_ROUTE, at = 2_000))
        IduCarNavGuidanceBus.refresh(1_000 + IduCarNavGuidanceBus.APP_FRESH_MS + 1)

        assertEquals(IduCarNavSource.IDUCAR_ROUTE, IduCarNavGuidanceBus.current.value?.source)
    }

    @Test
    fun `clearing the last source empties the guidance`() {
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.GOOGLE_MAPS, at = 1_000))
        IduCarNavGuidanceBus.clear(IduCarNavSource.GOOGLE_MAPS, nowElapsedMillis = 1_500)

        assertNull(IduCarNavGuidanceBus.current.value)
    }

    @Test
    fun `the newest fresh app reading wins between two apps`() {
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.GOOGLE_MAPS, at = 1_000))
        IduCarNavGuidanceBus.publish(turn(IduCarNavSource.WAZE, at = 3_000), nowElapsedMillis = 3_000)

        assertEquals(IduCarNavSource.WAZE, IduCarNavGuidanceBus.current.value?.source)
    }
}
