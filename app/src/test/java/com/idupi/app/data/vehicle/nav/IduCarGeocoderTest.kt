package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarGeocoderTest {

    @Test
    fun `request url targets nominatim with chile and no personal data`() {
        val url = IduCarGeocoder.requestUrl("Costanera Center", near = null)
        assertTrue(url.startsWith("https://nominatim.openstreetmap.org/search?"))
        assertTrue(url.contains("format=jsonv2"))
        assertTrue(url.contains("limit=1"))
        assertTrue(url.contains("countrycodes=cl"))
        assertTrue(url.contains("q=Costanera%20Center"))
        assertTrue(!url.contains("viewbox="))
        assertTrue(!url.contains("email"))
    }

    @Test
    fun `request url biases around the known position`() {
        val url = IduCarGeocoder.requestUrl(
            "Costanera Center",
            near = IduCarRoutePoint(-33.4489, -70.6693),
        )
        assertTrue(url.contains("viewbox=-71.1693,-32.9489,-70.1693,-33.9489"))
        assertTrue(url.contains("bounded=0"))
    }

    @Test
    fun `parses the first result`() {
        val payload = """
            [
              {
                "lat": "-33.4172",
                "lon": "-70.6062",
                "name": "Costanera Center",
                "display_name": "Costanera Center, Providencia, Región Metropolitana, Chile"
              }
            ]
        """.trimIndent()
        val place = IduCarGeocoder.parse(payload)
        assertEquals(-33.4172, place!!.latitude, 0.000001)
        assertEquals(-70.6062, place.longitude, 0.000001)
        assertEquals("Costanera Center", place.label)
    }

    @Test
    fun `falls back to the first display name segment`() {
        val payload = """
            [{"lat":"-33.45","lon":"-70.67","display_name":"Plaza Italia, Providencia, Chile"}]
        """.trimIndent()
        val place = IduCarGeocoder.parse(payload)
        assertEquals("Plaza Italia", place!!.label)
    }

    @Test
    fun `empty answer and malformed payload return null`() {
        assertNull(IduCarGeocoder.parse("[]"))
        assertNull(IduCarGeocoder.parse("{}"))
        assertNull(IduCarGeocoder.parse("not json"))
    }
}
