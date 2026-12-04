package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarGeocodedPlace
import com.idupi.app.data.vehicle.nav.IduCarRoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarPlaceOptionsTest {

    private fun place(
        label: String,
        latitude: Double = -41.47,
        longitude: Double = -72.94,
        street: String? = null,
        city: String? = null,
    ) = IduCarGeocodedPlace(
        latitude = latitude,
        longitude = longitude,
        label = label,
        street = street,
        city = city,
    )

    @Test
    fun `under a kilometre reads in metres`() {
        assertEquals("350 m", IduCarPlaceDistance.format(350.4))
        assertEquals("0 m", IduCarPlaceDistance.format(0.0))
    }

    @Test
    fun `over a kilometre reads one decimal with a comma`() {
        assertEquals("1,2 km", IduCarPlaceDistance.format(1_240.0))
        assertEquals("12,4 km", IduCarPlaceDistance.format(12_400.0))
    }

    @Test
    fun `no distance without a usable value`() {
        assertNull(IduCarPlaceDistance.format(null))
        assertNull(IduCarPlaceDistance.format(-1.0))
        assertNull(IduCarPlaceDistance.format(Double.NaN))
    }

    @Test
    fun `straight line distance comes from the origin`() {
        val text = IduCarPlaceDistance.distanceText(
            origin = IduCarRoutePoint(0.0, 0.0),
            place = place("Uno", latitude = 0.01, longitude = 0.0),
        )
        assertEquals("1,1 km", text)
        assertNull(IduCarPlaceDistance.distanceText(null, place("Uno")))
    }

    @Test
    fun `options put the chosen place first and drop duplicates`() {
        val chosen = place("Mall Costanera")
        val options = IduCarPlaceOptionsPolicy.build(
            chosen = chosen,
            candidates = listOf(
                chosen.copy(label = "Mall Costanera"),
                place("Mall Paseo", latitude = -41.48),
            ),
            origin = IduCarRoutePoint(-41.47, -72.94),
        )
        assertEquals(listOf("Mall Costanera", "Mall Paseo"), options.map { it.label })
    }

    @Test
    fun `options never exceed the candidate limit`() {
        val options = IduCarPlaceOptionsPolicy.build(
            chosen = place("Uno"),
            candidates = listOf(
                place("Dos", latitude = -41.48),
                place("Tres", latitude = -41.49),
                place("Cuatro", latitude = -41.50),
            ),
            origin = null,
        )
        assertEquals(3, options.size)
        assertEquals(listOf("Uno", "Dos", "Tres"), options.map { it.label })
    }

    @Test
    fun `detail joins street and city without repeating the label`() {
        assertEquals(
            "Av. Costanera 123, Puerto Montt",
            IduCarPlaceOptionsPolicy.detail(
                place("Mall Costanera", street = "Av. Costanera 123", city = "Puerto Montt"),
            ),
        )
        assertEquals(
            "Puerto Montt",
            IduCarPlaceOptionsPolicy.detail(place("Puerto Montt", city = "Puerto Montt")),
        )
        assertEquals("", IduCarPlaceOptionsPolicy.detail(place("Sin datos")))
    }
}
