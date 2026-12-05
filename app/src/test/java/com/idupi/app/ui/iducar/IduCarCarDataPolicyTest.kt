package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarCarDataPolicyTest {

    @Test
    fun `the odometer reuses the existing kilometre format`() {
        assertEquals("24.532 km", IduCarCarDataPolicy.odometerText(24_532))
    }

    @Test
    fun `a short trip reads in metres`() {
        assertEquals("850 m", IduCarCarDataPolicy.distanceText(850.4))
    }

    @Test
    fun `a longer trip uses one decimal and a comma`() {
        assertEquals("12,3 km", IduCarCarDataPolicy.distanceText(12_340.0))
    }

    @Test
    fun `the duration reads minutes and hours`() {
        assertEquals("24 min", IduCarCarDataPolicy.durationText(24 * 60_000L))
        assertEquals("1 h 05 min", IduCarCarDataPolicy.durationText(65 * 60_000L))
        assertEquals("0 min", IduCarCarDataPolicy.durationText(0L))
    }

    @Test
    fun `the trip joins distance and duration`() {
        assertEquals(
            "12,3 km · 24 min",
            IduCarCarDataPolicy.tripText(12_340.0, 24 * 60_000L),
        )
        assertEquals("850 m", IduCarCarDataPolicy.tripText(850.0, null))
        assertNull(IduCarCarDataPolicy.tripText(null, null))
    }

    @Test
    fun `unknown data produces no rows`() {
        val data = IduCarCarDataPolicy.build(
            odometerKm = null,
            tripDistanceMeters = null,
            tripDurationMillis = null,
            nextServiceText = null,
        )
        assertTrue(data.rows().isEmpty())
        assertNull(data.odometerText)
    }

    @Test
    fun `rows stack odometer trip and next service`() {
        val rows = IduCarCarDataPolicy.build(
            odometerKm = 24_532,
            tripDistanceMeters = 12_340.0,
            tripDurationMillis = 24 * 60_000L,
            nextServiceText = "en 1.160 km",
        ).rows()

        assertEquals(
            listOf(
                IduCarCarDataRow("Odómetro", "24.532 km"),
                IduCarCarDataRow("Viaje", "12,3 km · 24 min"),
                IduCarCarDataRow("Próx. servicio", "en 1.160 km"),
            ),
            rows,
        )
    }

    @Test
    fun `invalid values are omitted instead of shown`() {
        val data = IduCarCarDataPolicy.build(
            odometerKm = -1,
            tripDistanceMeters = Double.NaN,
            tripDurationMillis = -5L,
            nextServiceText = " ",
        )
        assertTrue(data.rows().isEmpty())
    }

    @Test
    fun `the wide style keeps three bigger rows`() {
        val style = IduCarCarDataPolicy.style(compact = false)

        assertEquals(3, style.maxRows)
        assertTrue(style.labelSp > 9f)
        assertTrue(style.valueSp > 9f)
        assertEquals(38f, style.speedSp, 0f)
    }

    @Test
    fun `the compact style drops the lowest priority row and still grows the type`() {
        val style = IduCarCarDataPolicy.style(compact = true)
        val rows = IduCarCarDataPolicy.visibleRows(
            rows = IduCarCarDataPolicy.build(
                odometerKm = 24_532,
                tripDistanceMeters = 12_340.0,
                tripDurationMillis = 24 * 60_000L,
                nextServiceText = "en 1.160 km",
            ).rows(),
            maxRows = style.maxRows,
        )

        assertEquals(2, style.maxRows)
        assertTrue(style.labelSp > 7f)
        assertTrue(style.valueSp > 8f)
        assertEquals(listOf("Odómetro", "Viaje"), rows.map { it.label })
    }

    @Test
    fun `the focus chip keeps the odometer and the trip`() {
        val style = IduCarCarDataPolicy.style(compact = true, focus = true)
        val rows = IduCarCarDataPolicy.visibleRows(
            rows = IduCarCarDataPolicy.build(
                odometerKm = 24_532,
                tripDistanceMeters = 12_340.0,
                tripDurationMillis = 24 * 60_000L,
                nextServiceText = "en 1.160 km",
            ).rows(),
            maxRows = style.maxRows,
        )

        assertEquals(listOf("Odómetro", "Viaje"), rows.map { it.label })
        assertTrue(style.speedSp >= 24f)
        assertTrue(style.labelSp >= 9f)
        assertTrue(style.valueSp >= 10f)
    }
}
