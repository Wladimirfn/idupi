package com.idupi.app.ui.iducar

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMiniMapRouteTest {

    private val santiago = IduCarMiniMapPoint(-33.4489, -70.6693)
    private val providencia = IduCarMiniMapPoint(-33.4320, -70.6090)

    @Test
    fun `route js draws the polyline on the loaded map`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setRoute(" +
                "[[-33.448900,-70.669300],[-33.432000,-70.609000]]);}",
            IduCarMiniMapWeb.routeJs(listOf(santiago, providencia)),
        )
    }

    @Test
    fun `route js is empty without points`() {
        assertEquals("", IduCarMiniMapWeb.routeJs(emptyList()))
        assertEquals("", IduCarMiniMapWeb.routeJs(listOf(santiago)))
    }

    @Test
    fun `clear route js targets the map`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.clearRoute();}",
            IduCarMiniMapWeb.clearRouteJs(),
        )
    }

    @Test
    fun `route coordinates use a dot even with a comma locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val script = IduCarMiniMapWeb.routeJs(listOf(santiago, providencia))
            assertTrue(script.contains("-33.448900,-70.669300"))
            assertTrue(!script.contains("-33,448900"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun `simplification keeps the first and last point and stays under the cap`() {
        val points = (0 until 1_000).map { i ->
            IduCarMiniMapPoint(-33.40 - i * 0.00001, -70.60 - i * 0.00001)
        }
        val simplified = IduCarMiniMapWeb.simplifyRoute(points)
        assertTrue(simplified.size <= IduCarMiniMapWeb.ROUTE_MAX_POINTS)
        assertEquals(points.first(), simplified.first())
        assertEquals(points.last(), simplified.last())
        assertTrue(simplified.all { it in points })
    }

    @Test
    fun `simplification leaves a short route untouched`() {
        val points = listOf(santiago, providencia)
        assertEquals(points, IduCarMiniMapWeb.simplifyRoute(points))
    }

    @Test
    fun `the page exposes the route layer and both theme colours`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        assertTrue(html.contains("setRoute"))
        assertTrue(html.contains("clearRoute"))
        assertTrue(html.contains(IduCarMiniMapWeb.ROUTE_DAY_COLOR))
        assertTrue(html.contains(IduCarMiniMapWeb.ROUTE_NIGHT_COLOR))
        assertTrue(html.contains(IduCarMiniMapWeb.ROUTE_DAY_OUTLINE))
        assertTrue(html.contains(IduCarMiniMapWeb.ROUTE_NIGHT_OUTLINE))
        assertTrue(html.contains("weight: ${IduCarMiniMapWeb.ROUTE_WEIGHT}"))
        assertTrue(html.contains("weight: ${IduCarMiniMapWeb.ROUTE_OUTLINE_WEIGHT}"))
        assertTrue(!html.contains("__"))
    }
}
