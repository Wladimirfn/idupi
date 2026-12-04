package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarRouteClientTest {

    private val osrmResponse = """
        {
          "code": "Ok",
          "routes": [
            {
              "distance": 1840.6,
              "duration": 312.4,
              "geometry": {
                "type": "LineString",
                "coordinates": [
                  [-70.669300, -33.448900],
                  [-70.665000, -33.448500],
                  [-70.661000, -33.447900],
                  [-70.657000, -33.447500]
                ]
              },
              "legs": [
                {
                  "distance": 1840.6,
                  "duration": 312.4,
                  "steps": [
                    {
                      "distance": 0.0,
                      "name": "Av. Libertador Bernardo O'Higgins",
                      "maneuver": {
                        "location": [-70.669300, -33.448900],
                        "type": "depart"
                      }
                    },
                    {
                      "distance": 820.1,
                      "name": "Av. Providencia",
                      "maneuver": {
                        "location": [-70.663000, -33.448600],
                        "type": "turn",
                        "modifier": "left"
                      }
                    },
                    {
                      "distance": 640.0,
                      "name": "Rotonda Pérez Rosales",
                      "maneuver": {
                        "location": [-70.658000, -33.447800],
                        "type": "roundabout",
                        "exit": 2
                      }
                    },
                    {
                      "distance": 380.5,
                      "name": "Av. Costanera",
                      "maneuver": {
                        "location": [-70.657000, -33.447500],
                        "type": "arrive"
                      }
                    }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    @Test
    fun `parses distance duration geometry and steps`() {
        val route = IduCarRouteClient.parse(osrmResponse)
        assertNotNull(route)
        route!!

        assertEquals(1840.6, route.distanceMeters, 0.001)
        assertEquals(312.4, route.durationSeconds, 0.001)
        assertEquals(4, route.points.size)
        // OSRM encodes [longitude, latitude]; the model exposes lat/lon.
        assertEquals(-33.4489, route.points.first().latitude, 0.000001)
        assertEquals(-70.6693, route.points.first().longitude, 0.000001)

        assertEquals(4, route.steps.size)
        val turn = route.steps[1]
        assertEquals(-33.4486, turn.latitude, 0.000001)
        assertEquals(-70.6630, turn.longitude, 0.000001)
        assertEquals("turn", turn.type)
        assertEquals("left", turn.modifier)
        assertEquals("Av. Providencia", turn.name)
        assertEquals(820.1, turn.distanceMeters, 0.001)

        val roundabout = route.steps[2]
        assertEquals("roundabout", roundabout.type)
        assertEquals(2, roundabout.exit)
        assertEquals("arrive", route.steps.last().type)
    }

    @Test
    fun `flattens steps from every leg`() {
        val twoLegs = """
            {
              "code": "Ok",
              "routes": [
                {
                  "distance": 100.0,
                  "duration": 60.0,
                  "geometry": {
                    "type": "LineString",
                    "coordinates": [[-70.60, -33.40], [-70.59, -33.39]]
                  },
                  "legs": [
                    {
                      "steps": [
                        {
                          "distance": 10.0,
                          "name": "A",
                          "maneuver": {"location": [-70.60, -33.40], "type": "depart"}
                        }
                      ]
                    },
                    {
                      "steps": [
                        {
                          "distance": 20.0,
                          "name": "B",
                          "maneuver": {"location": [-70.59, -33.39], "type": "arrive"}
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val route = IduCarRouteClient.parse(twoLegs)
        assertNotNull(route)
        assertEquals(2, route!!.steps.size)
        assertEquals("A", route.steps[0].name)
        assertEquals("B", route.steps[1].name)
    }

    @Test
    fun `returns null on an error code`() {
        val error = """{"code":"NoRoute","message":"Impossible route between points"}"""
        assertNull(IduCarRouteClient.parse(error))
    }

    @Test
    fun `returns null on malformed json`() {
        assertNull(IduCarRouteClient.parse("{not json"))
        assertNull(IduCarRouteClient.parse(""))
    }

    @Test
    fun `returns null when the payload has no route`() {
        assertNull(IduCarRouteClient.parse("""{"code":"Ok","routes":[]}"""))
    }

    @Test
    fun `request url carries lon lat pairs and the options`() {
        val url = IduCarRouteClient.requestUrl(
            from = IduCarRoutePoint(-33.4489, -70.6693),
            to = IduCarRoutePoint(-33.4372, -70.6506),
        )
        assertEquals(
            "https://router.project-osrm.org/route/v1/driving/" +
                "-70.669300,-33.448900;-70.650600,-33.437200" +
                "?overview=full&geometries=geojson&steps=true",
            url,
        )
        assertTrue(url.contains("steps=true"))
    }
}
