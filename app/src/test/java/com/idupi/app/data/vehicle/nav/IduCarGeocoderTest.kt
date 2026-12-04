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
    fun `biased search asks for five results`() {
        val url = IduCarGeocoder.requestUrl(
            "Temuco",
            near = IduCarRoutePoint(-41.4693, -72.9424),
            limit = 5,
        )
        assertTrue(url.contains("limit=5"))
        assertTrue(url.contains("viewbox="))
    }

    @Test
    fun `settlement url asks for three settlements without a viewbox`() {
        val url = IduCarGeocoder.settlementUrl("Osorno")
        assertTrue(url.startsWith("https://nominatim.openstreetmap.org/search?"))
        assertTrue(url.contains("limit=3"))
        assertTrue(url.contains("countrycodes=cl"))
        assertTrue(url.contains("featureType=settlement"))
        assertTrue(url.contains("q=Osorno"))
        assertTrue(!url.contains("viewbox="))
        assertTrue(!url.contains("email"))
    }

    @Test
    fun `clean query strips articles fillers and trailing punctuation`() {
        assertEquals("Osorno", IduCarGeocoder.cleanQuery("la ciudad de Osorno."))
        assertEquals("Temuco", IduCarGeocoder.cleanQuery("  El Temuco!  "))
        assertEquals("mall", IduCarGeocoder.cleanQuery("al mall"))
        assertEquals("playa", IduCarGeocoder.cleanQuery("a la playa"))
        assertEquals("Osorno", IduCarGeocoder.cleanQuery("a Osorno?"))
        assertEquals("Valparaíso", IduCarGeocoder.cleanQuery("«la ciudad de Valparaíso»"))
        assertEquals("", IduCarGeocoder.cleanQuery("  el  "))
    }

    @Test
    fun `clean query keeps names that merely start with the article letters`() {
        assertEquals("Arica", IduCarGeocoder.cleanQuery("Arica"))
        assertEquals("Algarrobo", IduCarGeocoder.cleanQuery("Algarrobo"))
        assertEquals("Lampa", IduCarGeocoder.cleanQuery("Lampa"))
    }

    @Test
    fun `an exact settlement name wins over a landmark`() {
        val payload = """
            [
              {
                "lat": "-41.1094",
                "lon": "-72.4930",
                "name": "Volcán Osorno",
                "display_name": "Volcán Osorno, Los Lagos, Chile"
              },
              {
                "lat": "-40.5739",
                "lon": "-73.1339",
                "name": "Osorno",
                "display_name": "Osorno, Provincia de Osorno, Los Lagos, Chile"
              }
            ]
        """.trimIndent()
        val results = IduCarGeocoder.parseAll(payload)
        assertEquals(2, results.size)
        assertEquals("Osorno", IduCarGeocoder.selectSettlement(results, "osorno")?.label)
    }

    @Test
    fun `settlement selection ignores accents and case`() {
        val payload = """
            [{"lat":"-33.45","lon":"-70.67","name":"MAIPÚ","display_name":"Maipú, Chile"}]
        """.trimIndent()
        val results = IduCarGeocoder.parseAll(payload)
        assertEquals("MAIPÚ", IduCarGeocoder.selectSettlement(results, "maipu")?.label)
        assertNull(IduCarGeocoder.selectSettlement(results, "Maipu Norte"))
    }

    @Test
    fun `biased selection prefers a name containing the query`() {
        val payload = """
            [
              {"lat":"-41.47","lon":"-72.94","name":"Muelle de Puerto Montt","display_name":"Muelle, Chile"},
              {"lat":"-38.7359","lon":"-72.5904","name":"Temuco","display_name":"Temuco, La Araucanía, Chile"}
            ]
        """.trimIndent()
        val results = IduCarGeocoder.parseAll(payload)
        assertEquals("Temuco", IduCarGeocoder.selectBiased(results, "temuco")?.label)
    }

    @Test
    fun `biased selection falls back to the first result`() {
        val payload = """
            [{"lat":"-33.45","lon":"-70.67","name":"Calle Falsa 123","display_name":"Calle Falsa, Chile"}]
        """.trimIndent()
        val results = IduCarGeocoder.parseAll(payload)
        assertEquals("Calle Falsa 123", IduCarGeocoder.selectBiased(results, "Temuco")?.label)
        assertNull(IduCarGeocoder.selectBiased(emptyList(), "Temuco"))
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
