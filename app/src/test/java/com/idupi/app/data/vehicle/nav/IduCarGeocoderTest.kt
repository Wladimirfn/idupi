package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.test.runTest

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
        assertTrue(url.contains("bounded=1"))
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
        assertEquals(
            "mall costanera, puerto montt",
            IduCarGeocoder.cleanQuery("al mall costanera en puerto montt"),
        )
        assertEquals("en", IduCarGeocoder.cleanQuery("en"))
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
    fun `containing selection prefers a name with the query`() {
        val payload = """
            [
              {"lat":"-41.47","lon":"-72.94","name":"Muelle de Puerto Montt","display_name":"Muelle, Chile"},
              {"lat":"-38.7359","lon":"-72.5904","name":"Temuco","display_name":"Temuco, La Araucanía, Chile"}
            ]
        """.trimIndent()
        val results = IduCarGeocoder.parseAll(payload)
        assertEquals("Temuco", IduCarGeocoder.selectContaining(results, "temuco")?.label)
        assertNull(IduCarGeocoder.selectContaining(results, "osorno"))
        assertNull(IduCarGeocoder.selectContaining(emptyList(), "Temuco"))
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

    @Test
    fun `photon url targets chile with any feature and eight results`() {
        val url = IduCarGeocoder.photonUrl("punta arena", near = null)
        assertTrue(url.startsWith("https://photon.komoot.io/api/?"))
        assertTrue(url.contains("q=punta%20arena"))
        assertTrue(url.contains("limit=8"))
        assertTrue(!url.contains("osm_tag="))
        assertTrue(url.contains("bbox=-76,-56,-66,-17"))
        assertTrue(!url.contains("lat="))
        assertTrue(!url.contains("lon="))
    }

    @Test
    fun `photon url carries the location bias when known`() {
        val url = IduCarGeocoder.photonUrl(
            "punta arena",
            near = IduCarRoutePoint(-53.1638, -70.9171),
        )
        assertTrue(url.contains("lat=-53.1638"))
        assertTrue(url.contains("lon=-70.9171"))
    }

    @Test
    fun `photon parsing reads lon lat and properties name`() {
        val payload = """
            {
              "type": "FeatureCollection",
              "features": [
                {
                  "type": "Feature",
                  "properties": { "name": "Punta Arenas", "country": "Chile" },
                  "geometry": { "type": "Point", "coordinates": [-70.9171, -53.1638] }
                },
                {
                  "type": "Feature",
                  "properties": { "country": "Chile" },
                  "geometry": { "type": "Point", "coordinates": [-70.0, -50.0] }
                }
              ]
            }
        """.trimIndent()
        val results = IduCarGeocoder.parsePhotonAll(payload)
        assertEquals(1, results.size)
        assertEquals("Punta Arenas", results.first().label)
        assertEquals(-53.1638, results.first().latitude, 0.000001)
        assertEquals(-70.9171, results.first().longitude, 0.000001)
        assertTrue(IduCarGeocoder.parsePhotonAll("{}").isEmpty())
        assertTrue(IduCarGeocoder.parsePhotonAll("not json").isEmpty())
    }

    @Test
    fun `photon acceptance tolerates a dropped or swapped letter`() {
        assertTrue(IduCarGeocoder.photonAccepts("Punta Arenas", "punta arena"))
        assertTrue(IduCarGeocoder.photonAccepts("Temuco", "temuko"))
        assertTrue(IduCarGeocoder.photonAccepts("Punta Arenas", "punta"))
    }

    @Test
    fun `photon acceptance rejects a different place`() {
        assertTrue(!IduCarGeocoder.photonAccepts("Puerto Octay", "osorno"))
        assertTrue(!IduCarGeocoder.photonAccepts("Punta Cerro de Arena", "punta arena"))
    }

    @Test
    fun `long queries allow three edits and short ones keep two`() {
        // Twelve characters, three extra letters: within the long budget.
        assertTrue(IduCarGeocoder.photonAccepts("Aconcagua", "aconcaguaxyz"))
        // Nine characters, the same three edits: rejected.
        assertTrue(!IduCarGeocoder.photonAccepts("Temuco", "temucoxyz"))
    }

    @Test
    fun `a non-matching biased result no longer beats a photon match`() {
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = listOf(place("Punta Cerro de Arena")),
            unbounded = emptyList(),
            photon = listOf(place("Punta Arenas")),
            cleanedQuery = "punta arena",
        )
        assertEquals("photon", choice?.kind)
        assertEquals("Punta Arenas", choice?.place?.label)
    }

    @Test
    fun `a name match still wins over a photon match`() {
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = listOf(place("Punta Arenas Centro")),
            unbounded = emptyList(),
            photon = listOf(place("Punta Arenas")),
            cleanedQuery = "punta arenas",
        )
        assertEquals("biased", choice?.kind)
    }

    @Test
    fun `without a photon match the old first results are the last resort`() {
        val biasedFirst = IduCarGeocoder.choosePlace(
            settlements = listOf(place("Puerto Montt")),
            biased = listOf(place("Muelle de Puerto Montt")),
            unbounded = emptyList(),
            photon = listOf(place("Puerto Octay")),
            cleanedQuery = "osorno",
        )
        assertEquals("biased", biasedFirst?.kind)
        assertEquals("Muelle de Puerto Montt", biasedFirst?.place?.label)

        val unboundedFirst = IduCarGeocoder.choosePlace(
            settlements = listOf(place("Puerto Montt")),
            biased = emptyList(),
            unbounded = listOf(place("Calle Falsa 123")),
            photon = emptyList(),
            cleanedQuery = "osorno",
        )
        assertEquals("unbounded", unboundedFirst?.kind)

        val settlementFirst = IduCarGeocoder.choosePlace(
            settlements = listOf(place("Puerto Montt")),
            biased = emptyList(),
            unbounded = emptyList(),
            photon = emptyList(),
            cleanedQuery = "osorno",
        )
        assertEquals("settlement", settlementFirst?.kind)
        assertNull(
            IduCarGeocoder.choosePlace(
                settlements = emptyList(),
                biased = emptyList(),
                unbounded = emptyList(),
                photon = emptyList(),
                cleanedQuery = "osorno",
            ),
        )
    }

    @Test
    fun `photon token matching ignores stopwords accents and numbers`() {
        val mall = IduCarGeocodedPlace(
            latitude = -41.47,
            longitude = -72.94,
            label = "Mall Costanera",
            city = "Puerto Montt",
        )
        assertTrue(IduCarGeocoder.photonMatches(mall, "mall costanera 123 de puerto montt"))
        assertTrue(!IduCarGeocoder.photonMatches(mall.copy(city = null), "mall costanera puerto montt"))
    }

    @Test
    fun `mall query picks the photon mall fixture`() {
        val payload = """
            {
              "features": [
                {
                  "properties": {
                    "name": "Mall Costanera",
                    "city": "Puerto Montt",
                    "osm_key": "shop",
                    "osm_value": "mall"
                  },
                  "geometry": { "coordinates": [-72.94, -41.47] }
                },
                {
                  "properties": {
                    "name": "Mall Paseo Costanera",
                    "city": "Puerto Montt",
                    "osm_key": "shop",
                    "osm_value": "mall"
                  },
                  "geometry": { "coordinates": [-72.95, -41.48] }
                }
              ]
            }
        """.trimIndent()
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = emptyList(),
            unbounded = emptyList(),
            photon = IduCarGeocoder.parsePhotonAll(payload),
            cleanedQuery = "mall costanera puerto montt",
        )
        assertEquals("photon", choice?.kind)
        assertEquals("Mall Costanera", choice?.place?.label)
    }

    @Test
    fun `street query with a house number prefers the matching address`() {
        val payload = """
            {
              "features": [
                {
                  "properties": {
                    "name": "Avenida Angelmó",
                    "street": "Avenida Angelmó",
                    "city": "Puerto Montt",
                    "osm_key": "highway",
                    "osm_value": "secondary"
                  },
                  "geometry": { "coordinates": [-72.93, -41.48] }
                },
                {
                  "properties": {
                    "name": "Avenida Angelmó",
                    "housenumber": "1800",
                    "street": "Avenida Angelmó",
                    "city": "Puerto Montt",
                    "osm_key": "place",
                    "osm_value": "house"
                  },
                  "geometry": { "coordinates": [-72.931, -41.481] }
                }
              ]
            }
        """.trimIndent()
        val results = IduCarGeocoder.parsePhotonAll(payload)
        assertEquals("Avenida Angelmó", results.first().street)
        assertEquals("Puerto Montt", results.last().city)
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = emptyList(),
            unbounded = emptyList(),
            photon = results,
            cleanedQuery = "avenida angelmo 1800 puerto montt",
        )
        assertEquals("photon", choice?.kind)
        assertEquals("Avenida Angelmó 1800", choice?.place?.label)
        assertEquals("1800", choice?.place?.houseNumber)
    }

    @Test
    fun `punta arena still picks the settlement fixture`() {
        val payload = """
            {
              "features": [
                {
                  "properties": { "name": "Punta Cerro de Arena", "city": "Puerto Montt" },
                  "geometry": { "coordinates": [-72.94, -41.47] }
                },
                {
                  "properties": { "name": "Punta Arenas", "city": "Punta Arenas" },
                  "geometry": { "coordinates": [-70.9171, -53.1638] }
                }
              ]
            }
        """.trimIndent()
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = emptyList(),
            unbounded = emptyList(),
            photon = IduCarGeocoder.parsePhotonAll(payload),
            cleanedQuery = "punta arena",
        )
        assertEquals("Punta Arenas", choice?.place?.label)
    }

    @Test
    fun `a photon fixture with no overlap returns none`() {
        val choice = IduCarGeocoder.choosePlace(
            settlements = emptyList(),
            biased = emptyList(),
            unbounded = emptyList(),
            photon = listOf(place("Volcán Osorno")),
            cleanedQuery = "mall costanera puerto montt",
        )
        assertNull(choice)
    }

    @Test
    fun `an equal spelling prefers the city over a nearby hamlet`() {
        val hamlet = place("Punta Arenas").copy(osmValue = "hamlet")
        val city = place("Punta Arenas").copy(osmValue = "city", latitude = -53.16)

        val chosen = IduCarGeocoder.selectPhoton(listOf(hamlet, city), "punta arena")

        assertEquals(-53.16, chosen!!.latitude, 0.0001)
    }

    @Test
    fun `google places answers first and carries the candidates`() = runTest {
        val google = listOf(
            place("Mall Costanera").copy(latitude = -41.47, city = "Puerto Montt"),
            place("Mall Paseo").copy(latitude = -41.48, city = "Puerto Montt"),
            place("Costanera Center").copy(latitude = -33.41, city = "Santiago"),
        )
        val fake = FakePlaces(IduCarPlacesOutcome.Found(google))

        val result = IduCarGeocoder.searchDetailed(
            query = "  la ciudad de Mall Costanera ",
            near = IduCarRoutePoint(-41.47, -72.94),
            places = fake,
        )

        assertEquals(1, fake.calls)
        assertEquals("Mall Costanera", fake.lastQuery)
        assertEquals("google", result.kind)
        assertEquals("Mall Costanera", result.place?.label)
        assertEquals(3, result.candidates.size)
        assertEquals("Mall Costanera", result.candidates.first().label)
    }

    @Test
    fun `search candidates takes the limit from the winning source`() = runTest {
        val google = (1..5).map { index ->
            place("Lugar $index").copy(latitude = -41.40 - index.toDouble() / 100.0)
        }
        val fake = FakePlaces(IduCarPlacesOutcome.Found(google))

        val candidates = IduCarGeocoder.searchCandidates(
            query = "mall",
            near = null,
            limit = 2,
            places = fake,
        )

        assertEquals(listOf("Lugar 1", "Lugar 2"), candidates.map { it.label })
    }

    @Test
    fun `candidates keep the chosen place first and drop its duplicate`() {
        val chosen = place("Mall Costanera").copy(latitude = -41.47)
        val candidates = IduCarGeocoder.candidatesFrom(
            choice = IduCarGeocoder.Choice(chosen, "biased"),
            settlements = emptyList(),
            biased = listOf(chosen.copy(), place("Mall Paseo").copy(latitude = -41.48)),
            unbounded = emptyList(),
            photon = emptyList(),
        )

        assertEquals(listOf("Mall Costanera", "Mall Paseo"), candidates.map { it.label })
    }

    @Test
    fun `detects a trailing house number and splits the city`() {
        val bare = IduCarGeocoder.detectHouseNumber("presidente ibañez 2191")
        assertEquals("2191", bare?.number)
        assertEquals("presidente ibañez", bare?.street)
        assertNull(bare?.city)

        val withCity = IduCarGeocoder.detectHouseNumber("presidente ibañez 2191 puerto montt")
        assertEquals("2191", withCity?.number)
        assertEquals("presidente ibañez", withCity?.street)
        assertEquals("puerto montt", withCity?.city)

        val avenue = IduCarGeocoder.detectHouseNumber("avenida presidente ibañez 2191")
        assertEquals("avenida presidente ibañez", avenue?.street)
    }

    @Test
    fun `detects marked house numbers`() {
        val forms = listOf(
            "presidente ibañez #2191",
            "presidente ibañez N° 2191",
            "presidente ibañez Nº 2191",
            "presidente ibañez número 2191",
            "presidente ibañez numero 2191",
        )
        for (raw in forms) {
            val house = IduCarGeocoder.detectHouseNumber(raw)
            assertEquals(raw, "2191", house?.number)
            assertEquals(raw, "presidente ibañez", house?.street)
        }
    }

    @Test
    fun `a date-like number is a street name not a house`() {
        assertNull(IduCarGeocoder.detectHouseNumber("11 de septiembre"))
        assertNull(IduCarGeocoder.detectHouseNumber("avenida 18 de septiembre"))
        assertNull(IduCarGeocoder.detectHouseNumber("mall costanera"))
        assertEquals(
            "avenida 18 de septiembre",
            IduCarGeocoder.detectHouseNumber("avenida 18 de septiembre 2191")?.street,
        )
    }

    @Test
    fun `house url is a structured nominatim request`() {
        val url = IduCarGeocoder.houseUrl(
            IduCarHouseQuery("2191", "presidente ibañez", "puerto montt"),
        )
        assertTrue(url.startsWith("https://nominatim.openstreetmap.org/search?"))
        assertTrue(url.contains("street=2191%20presidente%20iba%C3%B1ez"))
        assertTrue(url.contains("city=puerto%20montt"))
        assertTrue(url.contains("addressdetails=1"))
        assertTrue(url.contains("countrycodes=cl"))
        assertTrue(url.contains("limit=5"))
        assertTrue(!url.contains("email"))

        val noCity = IduCarGeocoder.houseUrl(IduCarHouseQuery("2191", "presidente ibañez"))
        assertTrue(!noCity.contains("city="))
    }

    @Test
    fun `parses nominatim address details into a house label`() {
        val payload = """
            [
              {
                "lat": "-41.4693",
                "lon": "-72.9424",
                "name": "",
                "display_name": "2191, Presidente Ibáñez, Puerto Montt, Chile",
                "addresstype": "house",
                "address": {
                  "house_number": "2191",
                  "road": "Presidente Ibáñez",
                  "city": "Puerto Montt"
                }
              }
            ]
        """.trimIndent()
        val place = IduCarGeocoder.parse(payload)
        assertEquals("Presidente Ibáñez 2191", place?.label)
        assertEquals("2191", place?.houseNumber)
        assertEquals("Presidente Ibáñez", place?.street)
        assertEquals("Puerto Montt", place?.city)
        assertEquals("house", place?.osmValue)
        assertTrue(IduCarGeocoder.isHouseLevel(place!!, "2191"))
    }

    @Test
    fun `house acceptance rejects streets and neighbourhoods`() {
        val house = IduCarHouseQuery("2191", "presidente ibañez")
        val street = IduCarGeocodedPlace(
            latitude = -41.47,
            longitude = -72.94,
            label = "Avenida Presidente Ibáñez",
            street = "Avenida Presidente Ibáñez",
            osmValue = "secondary",
        )
        val neighbourhood = IduCarGeocodedPlace(
            latitude = -41.469,
            longitude = -72.943,
            label = "Población Presidente Ibáñez",
            osmValue = "neighbourhood",
        )
        val houseByNumber = IduCarGeocodedPlace(
            latitude = -41.4693,
            longitude = -72.9424,
            label = "Presidente Ibáñez 2191",
            houseNumber = "2191",
            street = "Presidente Ibáñez",
            osmValue = "yes",
        )

        assertNull(IduCarGeocoder.selectHouseMatch(listOf(street, neighbourhood), house))
        assertEquals(
            houseByNumber,
            IduCarGeocoder.selectHouseMatch(listOf(street, neighbourhood, houseByNumber), house),
        )
        assertTrue(!IduCarGeocoder.isHouseLevel(street, "2191"))
        assertTrue(!IduCarGeocoder.isHouseLevel(neighbourhood, "2191"))
        assertTrue(IduCarGeocoder.isHouseLevel(houseByNumber, "2191"))
    }

    @Test
    fun `photon house fixture from the puerto montt probe wins over street and neighbourhood`() {
        val payload = """
            {
              "features": [
                {
                  "properties": {
                    "name": "Avenida Presidente Ibáñez",
                    "street": "Avenida Presidente Ibáñez",
                    "city": "Puerto Montt",
                    "osm_key": "highway",
                    "osm_value": "secondary"
                  },
                  "geometry": { "coordinates": [-72.9424, -41.4693] }
                },
                {
                  "properties": {
                    "name": "Población Presidente Ibáñez",
                    "city": "Puerto Montt",
                    "osm_key": "place",
                    "osm_value": "neighbourhood"
                  },
                  "geometry": { "coordinates": [-72.9430, -41.4700] }
                },
                {
                  "properties": {
                    "name": "Presidente Ibáñez",
                    "housenumber": "2191",
                    "street": "Presidente Ibáñez",
                    "city": "Puerto Montt",
                    "osm_key": "place",
                    "osm_value": "house"
                  },
                  "geometry": { "coordinates": [-72.9410, -41.4690] }
                }
              ]
            }
        """.trimIndent()
        val house = IduCarGeocoder.detectHouseNumber("presidente ibañez 2191 puerto montt")!!
        val chosen = IduCarGeocoder.selectPhotonHouse(
            IduCarGeocoder.parsePhotonAll(payload),
            house,
        )
        assertEquals("Presidente Ibáñez 2191", chosen?.label)
        assertEquals("2191", chosen?.houseNumber)
    }

    @Test
    fun `photon fixture without a house level feature answers no house`() {
        val payload = """
            {
              "features": [
                {
                  "properties": {
                    "name": "Avenida Presidente Ibáñez",
                    "street": "Avenida Presidente Ibáñez",
                    "city": "Puerto Montt",
                    "osm_key": "highway",
                    "osm_value": "secondary"
                  },
                  "geometry": { "coordinates": [-72.9424, -41.4693] }
                },
                {
                  "properties": {
                    "name": "Población Presidente Ibáñez",
                    "city": "Puerto Montt",
                    "osm_key": "place",
                    "osm_value": "neighbourhood"
                  },
                  "geometry": { "coordinates": [-72.9430, -41.4700] }
                }
              ]
            }
        """.trimIndent()
        val house = IduCarGeocoder.detectHouseNumber("presidente ibañez 2191")!!
        assertNull(
            IduCarGeocoder.selectPhotonHouse(IduCarGeocoder.parsePhotonAll(payload), house),
        )
    }

    private class FakePlaces(private val outcome: IduCarPlacesOutcome) : IduCarPlacesSource {
        var calls = 0
        var lastQuery: String? = null

        override suspend fun search(query: String, near: IduCarRoutePoint?): IduCarPlacesOutcome {
            calls += 1
            lastQuery = query
            return outcome
        }
    }

    private fun place(name: String): IduCarGeocodedPlace =
        IduCarGeocodedPlace(latitude = -33.45, longitude = -70.67, label = name)
}
