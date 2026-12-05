package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VehicleResearchPolicyTest {

    private val asOf = "2026-12-05"

    private fun vehicle(plate: String = "ABCD12") = VehicleProfile(
        id = "veh-1",
        name = "Mi Celerio",
        brand = "Suzuki",
        model = "Celerio",
        year = 2023,
        plate = plate,
        specs = VehicleSpecSheet(
            versionLabel = "Suzuki Celerio 5MT GL",
            values = mapOf(
                VehicleSpecKey.ENGINE_TYPE to "K10C Dual Jet",
                VehicleSpecKey.DISPLACEMENT to "998 cc",
                VehicleSpecKey.TIRES to "165/70 R14",
            ),
        ),
    )

    private val validReply = """
        Claro, aquí están los datos:
        ```json
        {
          "marketValue": {"minClp": 5000000, "maxClp": 6200000, "notes": "Avisos de la Región Metropolitana."},
          "maintenancePlan": [
            {"km": 10000, "months": 12, "items": "Aceite y filtros"},
            {"km": 20000, "months": 24, "items": "Frenos y bujías"}
          ],
          "sources": ["https://www.chileautos.cl", "http://www.yapo.cl/autos"]
        }
        ```
    """.trimIndent()

    @Test
    fun `market prompt carries identity and spec facts but never the plate`() {
        val prompt = VehicleResearchPolicy.buildPrompt(
            vehicle = vehicle(),
            spec = vehicle().specs,
            kind = VehicleResearchKind.MARKET_VALUE_AND_PLAN,
        )

        assertTrue(prompt.contains("Suzuki"))
        assertTrue(prompt.contains("Celerio"))
        assertTrue(prompt.contains("2023"))
        assertTrue(prompt.contains("Suzuki Celerio 5MT GL"))
        assertTrue(prompt.contains("K10C Dual Jet"))
        assertTrue(prompt.contains("165/70 R14"))
        assertTrue(prompt.contains("Chileautos"))
        assertTrue(prompt.contains("pauta de mantención"))
        assertFalse(prompt, prompt.contains("ABCD12"))
        assertFalse(prompt, prompt.contains("patente ABCD12"))
    }

    @Test
    fun `report prompt caps the pasted text at twelve thousand characters`() {
        val prompt = VehicleResearchPolicy.buildReportPrompt("R".repeat(20_000))

        assertTrue(prompt.contains("RUT"))
        assertTrue(prompt.endsWith("R".repeat(VehicleResearchPolicy.MAX_REPORT_CHARS)))
        assertFalse(prompt.contains("R".repeat(VehicleResearchPolicy.MAX_REPORT_CHARS + 1)))
    }

    @Test
    fun `the report kind carries the extraction rules without pasted text`() {
        val prompt = VehicleResearchPolicy.buildPrompt(
            vehicle = vehicle(),
            spec = null,
            kind = VehicleResearchKind.REPORT_EXTRACT,
        )

        assertTrue(prompt.contains("tasacionFiscalClp"))
        assertTrue(prompt.contains("Ignora por completo los datos personales"))
        assertFalse(prompt.contains("ABCD12"))
    }

    @Test
    fun `parse tolerates prose and code fences`() {
        val result = requireNotNull(VehicleResearchPolicy.parse(validReply, asOf))

        val market = requireNotNull(result.marketValue)
        assertEquals(5_000_000L, market.minClp)
        assertEquals(6_200_000L, market.maxClp)
        assertEquals("Avisos de la Región Metropolitana.", market.notes)
        assertEquals(asOf, market.asOfIso)
        assertEquals(VehicleDataOrigin.AGENT, market.origin)
        assertEquals(2, market.sources.size)

        val plan = requireNotNull(result.maintenancePlan)
        assertEquals(2, plan.items.size)
        assertEquals(10_000, plan.items.first().km)
        assertEquals(12, plan.items.first().months)
        assertEquals("Aceite y filtros", plan.items.first().items)
        assertEquals(market.sources, plan.sources)
        assertEquals(VehicleDataOrigin.AGENT, plan.origin)
    }

    @Test
    fun `parse swaps an inverted range`() {
        val reply = """{"marketValue":{"minClp":9000000,"maxClp":7000000,"notes":""}}"""

        val market = requireNotNull(VehicleResearchPolicy.parse(reply, asOf)?.marketValue)

        assertEquals(7_000_000L, market.minClp)
        assertEquals(9_000_000L, market.maxClp)
    }

    @Test
    fun `parse rejects every source that is not an absolute http url`() {
        val reply = """
            {
              "marketValue": {"minClp": 1000000, "maxClp": 2000000, "notes": "x"},
              "sources": [
                "https://www.chileautos.cl",
                "http://www.yapo.cl",
                "javascript:alert(1)",
                "ftp://files.example.cl",
                "www.mercado libre.cl",
                "https://",
                123,
                "  https://www.autofact.cl/informe  "
              ]
            }
        """.trimIndent()

        val market = requireNotNull(VehicleResearchPolicy.parse(reply, asOf)?.marketValue)

        assertEquals(
            listOf("https://www.chileautos.cl", "http://www.yapo.cl", "https://www.autofact.cl/informe"),
            market.sources,
        )
    }

    @Test
    fun `parse caps plan rows, source count and string lengths`() {
        val items = (1..25).joinToString(",") { index ->
            """{"km":${index * 1_000},"months":$index,"items":"${"I".repeat(500)}"}"""
        }
        val longUrl = "https://example.cl/" + "a".repeat(600)
        val sources = (1..9).joinToString(",") { index -> """"https://example$index.cl"""" }
        val reply = """
            {
              "marketValue": {"minClp": 1000000, "maxClp": 2000000, "notes": "${"N".repeat(900)}"},
              "maintenancePlan": [$items],
              "sources": ["$longUrl", $sources]
            }
        """.trimIndent()

        val result = requireNotNull(VehicleResearchPolicy.parse(reply, asOf))
        val market = requireNotNull(result.marketValue)
        val plan = requireNotNull(result.maintenancePlan)

        assertEquals(VehicleResearchPolicy.MAX_PLAN_ITEMS, plan.items.size)
        assertEquals(VehicleResearchPolicy.MAX_SOURCES, market.sources.size)
        assertEquals(VehicleResearchPolicy.MAX_SOURCES, plan.sources.size)
        assertEquals(VehicleResearchPolicy.MAX_NOTES_CHARS, market.notes.length)
        assertEquals(VehicleResearchPolicy.MAX_ITEM_CHARS, plan.items.first().items.length)
        assertEquals(VehicleResearchPolicy.MAX_SOURCE_CHARS, market.sources.first().length)
    }

    @Test
    fun `parse ignores zero and negative prices`() {
        val reply = """{"marketValue":{"minClp":0,"maxClp":-500,"notes":""},"maintenancePlan":[]}"""

        assertNull(VehicleResearchPolicy.parse(reply, asOf))
    }

    @Test
    fun `parse returns null when the reply has no usable data`() {
        assertNull(VehicleResearchPolicy.parse(null, asOf))
        assertNull(VehicleResearchPolicy.parse("no json here", asOf))
        assertNull(VehicleResearchPolicy.parse("{broken", asOf))
        assertNull(
            VehicleResearchPolicy.parse(
                """{"marketValue":null,"maintenancePlan":[],"sources":[]}""",
                asOf,
            ),
        )
    }

    @Test
    fun `parse keeps a notes-only market value`() {
        val reply = """{"marketValue":{"minClp":null,"maxClp":null,"notes":"Sin avisos comparables."}}"""

        val market = requireNotNull(VehicleResearchPolicy.parse(reply, asOf)?.marketValue)

        assertNull(market.minClp)
        assertNull(market.maxClp)
        assertEquals("Sin avisos comparables.", market.notes)
    }

    @Test
    fun `parseReport extracts amounts, odometer, revision and known spec keys`() {
        val reply = """
            Aquí está la extracción:
            {
              "tasacionFiscalClp": "3.487.600",
              "permisoClp": 34876,
              "year": 2023,
              "odometerKm": 45210,
              "revisionTecnica": "Aprobada hasta 2027-04",
              "spec": {
                "TIRES": "165/70 R14",
                "seats": 5,
                "UNKNOWN_KEY": "ignored"
              },
              "owner": "Nombre Apellido",
              "rut": "12.345.678-9",
              "address": "Calle Falsa 123"
            }
        """.trimIndent()

        val extraction = requireNotNull(VehicleResearchPolicy.parseReport(reply))

        assertEquals(3_487_600L, extraction.tasacionFiscalClp)
        assertEquals(34_876L, extraction.permisoClp)
        assertEquals(2023, extraction.year)
        assertEquals(45_210, extraction.odometerKm)
        assertEquals("Aprobada hasta 2027-04", extraction.revisionTecnica)
        assertEquals(
            mapOf(VehicleSpecKey.TIRES to "165/70 R14", VehicleSpecKey.SEATS to "5"),
            extraction.spec,
        )
    }

    @Test
    fun `parseReport caps long values and rejects impossible numbers`() {
        val reply = """
            {
              "tasacionFiscalClp": 0,
              "permisoClp": -1,
              "year": 1200,
              "odometerKm": 99999999,
              "revisionTecnica": "${"R".repeat(800)}",
              "spec": {"TIRES": "${"T".repeat(120)}"}
            }
        """.trimIndent()

        val extraction = requireNotNull(VehicleResearchPolicy.parseReport(reply))

        assertNull(extraction.tasacionFiscalClp)
        assertNull(extraction.permisoClp)
        assertNull(extraction.year)
        assertNull(extraction.odometerKm)
        assertEquals(VehicleResearchPolicy.MAX_REVISION_CHARS, extraction.revisionTecnica.length)
        assertEquals(
            VehicleResearchPolicy.MAX_SPEC_VALUE_CHARS,
            extraction.spec.getValue(VehicleSpecKey.TIRES).length,
        )
    }

    @Test
    fun `parseReport returns null when nothing was extracted`() {
        assertNull(VehicleResearchPolicy.parseReport(null))
        assertNull(VehicleResearchPolicy.parseReport("not json"))
        assertNull(VehicleResearchPolicy.parseReport("{}"))
        assertNotNull(
            VehicleResearchPolicy.parseReport("""{"year": 2023}"""),
        )
    }
}
