package com.idupi.app.data.lan.care

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Exact LG SSAP/Luna payloads from the cleanup research (home-control T7). */
class LgCarePayloadsTest {

    private val json = Json

    @Test
    fun `read payload is category plus keys`() {
        assertEquals(
            json.parseToJsonElement(
                """{"category":"general","keys":["homePromotion","screenSaverAd"]}"""
            ),
            LgCarePayloads.readPayload("general", listOf("homePromotion", "screenSaverAd")),
        )
    }

    @Test
    fun `write payload nests the settings under the category`() {
        assertEquals(
            json.parseToJsonElement(
                """{"category":"option","settings":{"livePlus":"off"}}"""
            ),
            LgCarePayloads.writePayload("option", mapOf("livePlus" to "off")),
        )
    }

    @Test
    fun `alert payload is the exact createAlert shape from the doc`() {
        val settings = mapOf("homePromotion" to "off")
        val params = LgCarePayloads.writePayload("general", settings)
        val expected = buildJsonObject {
            put("message", " ")
            put("buttons", buildJsonArray {
                add(buildJsonObject {
                    put("label", "")
                    put("onClick", "luna://com.webos.settingsservice/setSystemSettings")
                    put("params", params)
                })
            })
            putJsonObject("onclose") {
                put("uri", "luna://com.webos.settingsservice/setSystemSettings")
                put("params", params)
            }
        }
        assertEquals(expected, LgCarePayloads.alertPayload("general", settings))
    }

    @Test
    fun `close alert carries only the returned id`() {
        assertEquals(
            json.parseToJsonElement("""{"alertId":"alert-1"}"""),
            LgCarePayloads.closeAlertPayload("alert-1"),
        )
    }

    @Test
    fun `settings parse from the nested settings object or the payload`() {
        val nested = json.parseToJsonElement(
            """{"returnValue":true,"settings":{"homePromotion":"on","screenSaverAd":null}}"""
        ) as JsonObject
        assertEquals("on", LgCarePayloads.parseSettings(nested)["homePromotion"])
        assertNull(LgCarePayloads.parseSettings(nested)["screenSaverAd"])

        val flat = json.parseToJsonElement("""{"livePlus":"off"}""") as JsonObject
        assertEquals("off", LgCarePayloads.parseSettings(flat)["livePlus"])
        assertTrue(LgCarePayloads.parseSettings(null).isEmpty())
    }

    @Test
    fun `alert id and return value are read defensively`() {
        val payload = json.parseToJsonElement(
            """{"returnValue":true,"alertId":"abc"}"""
        ) as JsonObject
        assertEquals("abc", LgCarePayloads.parseAlertId(payload))
        assertEquals(true, LgCarePayloads.returnValue(payload))
        assertEquals(payload, LgCarePayloads.accepted(payload))
        val refused = json.parseToJsonElement(
            """{"returnValue":false,"errorText":"no autorizado"}"""
        ) as JsonObject
        assertNull(LgCarePayloads.accepted(refused))
        assertEquals("no autorizado", LgCarePayloads.errorText(refused))
        assertNull(LgCarePayloads.parseAlertId(null))
    }

    @Test
    fun `update info merges the update and system fields`() {
        val update = json.parseToJsonElement(
            """{"product_name":"LG TV","major_ver":"05","minor_ver":"30"}"""
        ) as JsonObject
        val info = LgCarePayloads.parseUpdateInfo(update)
        assertEquals("LG TV", info.model)
        assertEquals("05.30", info.version)
        val system = json.parseToJsonElement(
            """{"modelName":"OLED55","firmwareVersion":"5.3.0"}"""
        ) as JsonObject
        val merged = LgCarePayloads.parseSystemInfo(system)
        assertEquals("OLED55", merged.model)
        assertEquals("5.3.0", merged.firmware)
    }
}
