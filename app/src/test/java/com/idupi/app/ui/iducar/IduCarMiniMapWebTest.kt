package com.idupi.app.ui.iducar

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMiniMapWebTest {

    @Test
    fun `html loads leaflet and both map styles`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        assertTrue(html.contains(IduCarMiniMapWeb.LEAFLET_CSS))
        assertTrue(html.contains(IduCarMiniMapWeb.LEAFLET_JS))
        assertTrue(html.contains(IduCarMiniMapWeb.LIGHT_TILES))
        assertTrue(html.contains(IduCarMiniMapWeb.NIGHT_TILE_FILTER))
        // CARTO dark tiles need an API key now; nothing may point at them.
        assertFalse(html.contains("cartocdn"))
        assertTrue(html.contains(IduCarMiniMapWeb.LIGHT_ATTRIBUTION))
        assertTrue(html.contains("window.idupiMap"))
        assertFalse(html.contains("__"))
    }

    @Test
    fun `the map page runs no zoom or fade animation`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        // R8: a car display must not redraw the tile pane for a transition.
        assertTrue(html.contains("zoomAnimation: false"))
        assertTrue(html.contains("fadeAnimation: false"))
        assertTrue(html.contains("markerZoomAnimation: false"))
    }

    @Test
    fun `html starts in the requested night mode and default position`() {
        val day = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        val night = IduCarMiniMapWeb.buildHtml(nightMode = true, point = null)

        assertTrue(day.contains("var night = false;"))
        assertTrue(night.contains("var night = true;"))
        assertTrue(day.contains(IduCarMiniMapWeb.formatCoordinate(IduCarMiniMapWeb.DEFAULT_LATITUDE)))
        assertTrue(day.contains(IduCarMiniMapWeb.formatCoordinate(IduCarMiniMapWeb.DEFAULT_LONGITUDE)))
    }

    @Test
    fun `html uses the given position when it is valid`() {
        val html = IduCarMiniMapWeb.buildHtml(
            nightMode = true,
            point = IduCarMiniMapPoint(-33.5, -70.6),
        )
        assertTrue(html.contains("-33.500000"))
        assertTrue(html.contains("-70.600000"))
    }

    @Test
    fun `html ignores an invalid position`() {
        val html = IduCarMiniMapWeb.buildHtml(
            nightMode = false,
            point = IduCarMiniMapPoint(Double.NaN, 0.0),
        )
        assertTrue(html.contains(IduCarMiniMapWeb.formatCoordinate(IduCarMiniMapWeb.DEFAULT_LATITUDE)))
    }

    @Test
    fun `position js moves the marker without reloading the page`() {
        val script = IduCarMiniMapWeb.positionJs(
            point = IduCarMiniMapPoint(-33.4489, -70.6693),
            headingDeg = 90f,
            interactive = true,
            recenter = false,
        )
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setPosition(" +
                "-33.448900,-70.669300,90.0,true,false);}",
            script,
        )
    }

    @Test
    fun `position js sends a null heading when there is none`() {
        val script = IduCarMiniMapWeb.positionJs(
            point = IduCarMiniMapPoint(-33.4489, -70.6693),
            headingDeg = null,
            interactive = false,
            recenter = true,
        )
        assertTrue(script.contains(",-70.669300,null,false,true);}"))
    }

    @Test
    fun `position js normalizes an out of range heading`() {
        val script = IduCarMiniMapWeb.positionJs(
            point = IduCarMiniMapPoint(0.0, 0.0),
            headingDeg = 370f,
            interactive = false,
            recenter = false,
        )
        assertTrue(script.contains(",10.0,"))
    }

    @Test
    fun `position js is empty for an invalid fix`() {
        assertEquals(
            "",
            IduCarMiniMapWeb.positionJs(
                point = IduCarMiniMapPoint(Double.NaN, 0.0),
                headingDeg = 0f,
                interactive = false,
                recenter = false,
            ),
        )
    }

    @Test
    fun `interaction and night scripts target the loaded map`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setInteractive(true);}",
            IduCarMiniMapWeb.interactionJs(true),
        )
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setNight(false);}",
            IduCarMiniMapWeb.nightJs(false),
        )
    }

    @Test
    fun `zoom js targets the loaded map and clamps to the tile range`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setZoom(17);}",
            IduCarMiniMapWeb.zoomJs(17),
        )
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setZoom(${IduCarMiniMapPolicy.MAX_ZOOM});}",
            IduCarMiniMapWeb.zoomJs(99),
        )
        assertEquals(
            "if(window.idupiMap){window.idupiMap.setZoom(0);}",
            IduCarMiniMapWeb.zoomJs(-3),
        )
    }

    @Test
    fun `resize js asks leaflet to measure the focus container`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.invalidateSize();}",
            IduCarMiniMapWeb.invalidateSizeJs(),
        )
    }

    @Test
    fun `recenter js centres the car at a clamped zoom`() {
        assertEquals(
            "if(window.idupiMap){window.idupiMap.recenter(-33.448900,-70.669300,17);}",
            IduCarMiniMapWeb.recenterJs(
                point = IduCarMiniMapPoint(-33.4489, -70.6693),
                zoom = 17,
            ),
        )
        assertEquals(
            "if(window.idupiMap){window.idupiMap.recenter(-33.448900,-70.669300,${IduCarMiniMapPolicy.MAX_ZOOM});}",
            IduCarMiniMapWeb.recenterJs(
                point = IduCarMiniMapPoint(-33.4489, -70.6693),
                zoom = 99,
            ),
        )
        assertEquals(
            "",
            IduCarMiniMapWeb.recenterJs(
                point = IduCarMiniMapPoint(Double.NaN, -70.6693),
                zoom = 17,
            ),
        )
    }

    @Test
    fun `the page exposes the focus bridge and the interaction events`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        assertTrue(html.contains(IduCarMiniMapWeb.BRIDGE_NAME))
        assertTrue(html.contains("map.on('click'"))
        assertTrue(html.contains("map.on('dragend'"))
        assertTrue(html.contains("map.on('zoomend'"))
        assertTrue(html.contains("recenter: recenter"))
        assertTrue(html.contains("notifyBridge('onTap')"))
        assertTrue(html.contains("notifyBridge('onInteraction')"))
        assertFalse(html.contains("__BRIDGE_NAME__"))
    }

    @Test
    fun `following at the driving zoom keeps the car centred`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        // R9g: a position push with recenter=true uses the app zoom (17 while
        // moving), not the user's last pinch, so the car stays centred.
        assertTrue(html.contains("map.setView(point, zoom, { animate: false });"))
    }

    @Test
    fun `the page exposes zoom and resize without animation`() {
        val html = IduCarMiniMapWeb.buildHtml(nightMode = false, point = null)
        assertTrue(html.contains("function setZoom("))
        assertTrue(html.contains("function invalidateSize("))
        assertTrue(html.contains("invalidateSize({ animate: false })"))
        assertTrue(html.contains("setZoom: setZoom"))
        assertTrue(html.contains("invalidateSize: invalidateSize"))
    }

    @Test
    fun `coordinates use a dot even with a comma locale`() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("-33.448900", IduCarMiniMapWeb.formatCoordinate(-33.4489))
            assertEquals("12.5", IduCarMiniMapWeb.formatDecimal(12.5f))
        } finally {
            Locale.setDefault(original)
        }
    }
}
