package com.idupi.app.data.vehicle.nav

import java.time.Instant
import java.time.ZoneOffset
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarPlacesClientTest {

    @Test
    fun `request posts a spanish text search for chile`() {
        val body = Json.parseToJsonElement(
            IduCarPlacesRequest.body("Mall Costanera", near = null),
        ).jsonObject
        assertEquals("Mall Costanera", body["textQuery"]!!.jsonPrimitive.content)
        assertEquals("es", body["languageCode"]!!.jsonPrimitive.content)
        assertEquals("CL", body["regionCode"]!!.jsonPrimitive.content)
        assertEquals(5, body["pageSize"]!!.jsonPrimitive.int)
        assertNull(body["locationBias"])
    }

    @Test
    fun `request biases a thirty kilometre circle around the car`() {
        val body = Json.parseToJsonElement(
            IduCarPlacesRequest.body(
                "Temuco",
                near = IduCarRoutePoint(-38.7359, -72.5904),
            ),
        ).jsonObject
        val circle = body["locationBias"]!!.jsonObject["circle"]!!.jsonObject
        val center = circle["center"]!!.jsonObject
        assertEquals(-38.7359, center["latitude"]!!.jsonPrimitive.content.toDouble(), 0.000001)
        assertEquals(-72.5904, center["longitude"]!!.jsonPrimitive.content.toDouble(), 0.000001)
        assertEquals(30_000.0, circle["radius"]!!.jsonPrimitive.content.toDouble(), 0.001)
    }

    @Test
    fun `field mask and headers ask only for what the cockpit uses`() {
        assertEquals(
            "places.displayName,places.formattedAddress,places.location",
            IduCarPlacesRequest.FIELD_MASK,
        )
        assertEquals("X-Goog-Api-Key", IduCarPlacesRequest.API_KEY_HEADER)
        assertEquals("X-Goog-FieldMask", IduCarPlacesRequest.FIELD_MASK_HEADER)
        assertEquals(
            "https://places.googleapis.com/v1/places:searchText",
            IduCarPlacesRequest.URL,
        )
    }

    @Test
    fun `parser reads the display name the address and the location`() {
        val places = IduCarPlacesParser.parse(
            """
            {"places":[
              {"displayName":{"text":"Mall Costanera","languageCode":"es"},
               "formattedAddress":"Av. Costanera 123, Puerto Montt, Los Lagos, Chile",
               "location":{"latitude":-41.4712,"longitude":-72.9384}},
              {"displayName":{"text":"Punta Arenas"},
               "formattedAddress":"Punta Arenas, Magallanes, Chile",
               "location":{"latitude":-53.1638,"longitude":-70.9171}}
            ]}
            """.trimIndent(),
        )
        assertEquals(2, places.size)
        assertEquals("Mall Costanera", places[0].label)
        assertEquals("Av. Costanera 123", places[0].street)
        assertEquals("Puerto Montt", places[0].city)
        assertEquals(-41.4712, places[0].latitude, 0.000001)
        assertEquals(-72.9384, places[0].longitude, 0.000001)
        assertEquals("Punta Arenas", places[1].label)
        assertNull(places[1].street)
        assertEquals("Punta Arenas", places[1].city)
    }

    @Test
    fun `parser tolerates an empty malformed or placeless body`() {
        assertTrue(IduCarPlacesParser.parse("{}").isEmpty())
        assertTrue(IduCarPlacesParser.parse("not json").isEmpty())
        assertTrue(IduCarPlacesParser.parse("""{"places":[{"displayName":{"text":""}}]}""").isEmpty())
    }

    @Test
    fun `formatted address splits street and city`() {
        assertEquals(
            IduCarPlacesAddressParts("Av. Costanera 123", "Puerto Montt"),
            IduCarPlacesAddress.split("Av. Costanera 123, Puerto Montt, Los Lagos, Chile"),
        )
        assertEquals(
            IduCarPlacesAddressParts(null, "Punta Arenas"),
            IduCarPlacesAddress.split("Punta Arenas, Magallanes, Chile"),
        )
        assertEquals(
            IduCarPlacesAddressParts(null, null),
            IduCarPlacesAddress.split(null),
        )
    }

    @Test
    fun `monthly cap stops before the free limit`() {
        val december = Instant.parse("2026-12-04T12:00:00Z").toEpochMilli()
        assertEquals("2026-12", IduCarPlacesQuotaPolicy.monthKey(december, ZoneOffset.UTC))
        assertTrue(IduCarPlacesQuotaPolicy.allows("2026-12", 4_499, "2026-12"))
        assertFalse(IduCarPlacesQuotaPolicy.allows("2026-12", 4_500, "2026-12"))
        assertTrue(IduCarPlacesQuotaPolicy.allows("2026-11", 4_500, "2026-12"))
        assertTrue(IduCarPlacesQuotaPolicy.allows(null, 0, "2026-12"))
    }

    @Test
    fun `request stays inside the text search body limits`() {
        assertTrue(IduCarPlacesRequest.PAGE_SIZE in 1..20)
        assertTrue(IduCarPlacesRequest.BIAS_RADIUS_METERS in 0.0..50_000.0)
        assertEquals("es", IduCarPlacesRequest.LANGUAGE_CODE)
        assertEquals("CL", IduCarPlacesRequest.REGION_CODE)
    }

    @Test
    fun `error parser reads status and reason without the message`() {
        val body = """
            {"error":{
              "code":400,
              "status":"INVALID_ARGUMENT",
              "message":"Request contains an invalid argument for Calle Falsa 123.",
              "details":[{
                "@type":"type.googleapis.com/google.rpc.ErrorInfo",
                "reason":"API_KEY_INVALID",
                "domain":"googleapis.com",
                "metadata":{"service":"places.googleapis.com"}
              }]
            }}
        """.trimIndent()
        val info = IduCarPlacesErrorParser.parse(body)
        assertEquals("INVALID_ARGUMENT", info.status)
        assertEquals("API_KEY_INVALID", info.reason)
        val line = IduCarPlacesErrorParser.logLine(400, body)
        assertEquals("places: http 400 status=INVALID_ARGUMENT reason=API_KEY_INVALID", line)
        assertFalse(line.contains("Calle Falsa"))
    }

    @Test
    fun `error parser reads a blocked service reason`() {
        val body = """
            {"error":{
              "code":403,
              "status":"PERMISSION_DENIED",
              "message":"Requests to this API are blocked.",
              "details":[{"reason":"API_KEY_SERVICE_BLOCKED"}]
            }}
        """.trimIndent()
        assertEquals(
            "places: http 403 status=PERMISSION_DENIED reason=API_KEY_SERVICE_BLOCKED",
            IduCarPlacesErrorParser.logLine(403, body),
        )
    }

    @Test
    fun `error parser keeps a non-json body to one clean line`() {
        assertEquals(
            "places: http 502 status=none reason=none",
            IduCarPlacesErrorParser.logLine(502, "<html>bad gateway</html>"),
        )
        assertEquals(
            "places: http 400 status=none reason=none",
            IduCarPlacesErrorParser.logLine(400, null),
        )
    }
}
