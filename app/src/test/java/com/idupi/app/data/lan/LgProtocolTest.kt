package com.idupi.app.data.lan

import com.idupi.app.data.lan.lg.LgApp
import com.idupi.app.data.lan.lg.LgProtocol
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** LG webOS SSAP request shapes, app mapping and Wake-on-LAN (T1). */
class LgProtocolTest {

    private val json = Json

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    @Test
    fun `register prompts on the tv and carries the manifest permissions`() {
        val message = json.parseToJsonElement(LgProtocol.registerMessage()).jsonObject
        assertEquals("register", message.string("type"))
        assertEquals("register_0", message.string("id"))
        val payload = message["payload"]!!.jsonObject
        assertEquals("PROMPT", payload.string("pairingType"))
        assertEquals("false", payload["forcePairing"].toString())
        assertNull(payload["client-key"])

        val manifest = payload["manifest"]!!.jsonObject
        val permissions = (manifest["permissions"] as JsonArray)
            .map { (it as JsonPrimitive).content }
        assertTrue(
            permissions.containsAll(
                listOf(
                    "LAUNCH",
                    "CONTROL_AUDIO",
                    "CONTROL_POWER",
                    "CONTROL_INPUT_TEXT",
                    "CONTROL_MOUSE_AND_KEYBOARD",
                    "READ_INSTALLED_APPS",
                    "APP_TO_APP",
                    "READ_INPUT_DEVICE_LIST",
                    "CONTROL_INPUT_MEDIA_PLAYBACK",
                    "CONTROL_DISPLAY",
                    "WRITE_NOTIFICATION_TOAST",
                )
            )
        )
        val signed = manifest["signed"]!!.jsonObject
        assertEquals("com.idupi.app", signed.string("appId"))
        assertEquals(1, (manifest["manifestVersion"] as JsonPrimitive).content.toInt())
    }

    @Test
    fun `register reuses a stored client key`() {
        val payload = json.parseToJsonElement(LgProtocol.registerMessage("key-123"))
            .jsonObject["payload"]!!.jsonObject
        assertEquals("key-123", payload.string("client-key"))
    }

    @Test
    fun `request envelope keeps id uri and payload`() {
        val message = json.parseToJsonElement(
            LgProtocol.requestMessage(
                "req_1",
                "ssap://audio/setVolume",
                LgProtocol.setVolumePayload(35),
            )
        ).jsonObject
        assertEquals("request", message.string("type"))
        assertEquals("req_1", message.string("id"))
        assertEquals("ssap://audio/setVolume", message.string("uri"))
        assertEquals(35, ((message["payload"]!!.jsonObject)["volume"] as JsonPrimitive).content.toInt())
    }

    @Test
    fun `pointer socket button text is the exact non-json form`() {
        assertEquals("type:button\nname:HOME\n\n", LgProtocol.buttonMessage("HOME"))
    }

    @Test
    fun `known apps map by name and ids pass through`() {
        assertEquals("youtube.leanback.v4", LgProtocol.appIdFor("YouTube"))
        assertEquals("netflix", LgProtocol.appIdFor("netflix"))
        assertEquals("com.webos.app.browser", LgProtocol.appIdFor("navegador"))
        assertEquals("amazon", LgProtocol.appIdFor("Prime Video"))
        assertEquals("spotify-beehive", LgProtocol.appIdFor("Spotify"))
        assertEquals("com.example.app", LgProtocol.appIdFor("com.example.app"))
        assertNull(LgProtocol.appIdFor("Disney+"))
    }

    @Test
    fun `keys map to pointer buttons and non-keys return null`() {
        assertEquals("HOME", LgProtocol.buttonFor(LanAction.Home))
        assertEquals("BACK", LgProtocol.buttonFor(LanAction.Back))
        assertEquals("ENTER", LgProtocol.buttonFor(LanAction.Ok))
        assertEquals("PLAY", LgProtocol.buttonFor(LanAction.Play))
        assertEquals("PAUSE", LgProtocol.buttonFor(LanAction.Pause))
        assertEquals("SEARCH", LgProtocol.buttonFor(LanAction.TvSearch))
        assertNull(LgProtocol.buttonFor(LanAction.VolumeUp()))
        assertNull(LgProtocol.buttonFor(LanAction.PowerOff))
        assertNull(LgProtocol.buttonFor(LanAction.SendText("x")))
    }

    @Test
    fun `ime payloads match the webos remote keyboard protocol`() {
        assertEquals(
            "ssap://com.webos.service.ime/registerRemoteKeyboard",
            LgProtocol.IME_URI,
        )
        assertEquals(0, LgProtocol.imeRegisterPayload().size)

        val insert = LgProtocol.imeInsertTextPayload("hola mundo")
        assertEquals("hola mundo", (insert["text"] as JsonPrimitive).content)
        assertEquals(0, (insert["replace"] as JsonPrimitive).content.toInt())

        val delete = LgProtocol.imeDeletePayload(3)
        assertEquals(3, (delete["count"] as JsonPrimitive).content.toInt())
        assertEquals(1, (LgProtocol.imeDeletePayload(0)["count"] as JsonPrimitive).content.toInt())
        assertEquals(100, (LgProtocol.imeDeletePayload(500)["count"] as JsonPrimitive).content.toInt())

        assertEquals("enter", (LgProtocol.imeEnterPayload()["type"] as JsonPrimitive).content)
    }

    @Test
    fun `input ids map hdmi and live tv`() {
        assertEquals("com.webos.app.hdmi2", LgProtocol.inputId("hdmi2"))
        assertEquals("com.webos.app.hdmi4", LgProtocol.inputId("HDMI 4"))
        assertEquals("com.webos.app.livetv", LgProtocol.inputId("tv"))
        assertEquals("com.webos.app.hdmi3", LgProtocol.inputId("com.webos.app.hdmi3"))
        assertEquals("otra-cosa", LgProtocol.inputId("otra-cosa"))
    }

    @Test
    fun `magic packet has the wol layout`() {
        val packet = LgProtocol.magicPacket("AA:BB:CC:DD:EE:FF")!!
        assertEquals(102, packet.size)
        assertArrayEquals(ByteArray(6) { 0xFF.toByte() }, packet.copyOfRange(0, 6))
        val mac = byteArrayOf(
            0xAA.toByte(),
            0xBB.toByte(),
            0xCC.toByte(),
            0xDD.toByte(),
            0xEE.toByte(),
            0xFF.toByte(),
        )
        repeat(16) { index ->
            assertArrayEquals(mac, packet.copyOfRange(6 + index * 6, 12 + index * 6))
        }
        assertNull(LgProtocol.magicPacket("no es una mac"))
        assertEquals(102, LgProtocol.magicPacket("aabbccddeeff")!!.size)
    }

    @Test
    fun `finds the first mac in network info`() {
        val payload = buildJsonObject {
            putJsonObject("interfaces") {
                put("name", "eth0")
                put("macAddress", "00:1A:2B:3C:4D:5E")
            }
        }
        assertEquals("00:1A:2B:3C:4D:5E", LgProtocol.findMac(payload))
        assertNull(LgProtocol.findMac(buildJsonObject { put("x", "nope") }))
    }

    @Test
    fun `registered client key is extracted from the ssap payload`() {
        val registered = json.parseToJsonElement(
            """{"type":"registered","payload":{"client-key":"abc"}}"""
        )
        assertEquals("abc", LgProtocol.clientKeyOf(registered))
        assertNull(LgProtocol.clientKeyOf(json.parseToJsonElement("""{"type":"error"}""")))
    }

    @Test
    fun `list apps are parsed and matched fuzzily`() {
        val apps = listOf(
            LgApp("youtube.leanback.v4", "YouTube"),
            LgApp("netflix", "Netflix"),
            LgApp("com.webos.app.browser", "Navegador"),
        )
        assertEquals("netflix", LgProtocol.matchApp("netfli", apps))
        assertEquals("youtube.leanback.v4", LgProtocol.matchApp("youtube", apps))
        assertEquals("com.webos.app.browser", LgProtocol.matchApp("navegador", apps))
        assertNull(LgProtocol.matchApp("disney", apps))

        val parsed = LgProtocol.parseApps(
            buildJsonArray {
                add(buildJsonObject {
                    put("id", "netflix")
                    put("title", "Netflix")
                })
                add(JsonPrimitive("basura"))
                add(buildJsonObject { put("title", "Sin id") })
            }
        )
        assertEquals(1, parsed.size)
    }

    @Test
    fun `parses getVolume from volumeStatus and muteStatus`() {
        val payload = json.parseToJsonElement(
            """{"returnValue":true,"volume":30,"muteStatus":true,""" +
                """"volumeStatus":{"volume":30,"maxVolume":100}}"""
        ) as JsonObject
        val volume = LgProtocol.parseVolume(payload)!!
        assertEquals(30, volume.level)
        assertEquals(100, volume.max)
        assertTrue(volume.muted)

        val statusOnly = json.parseToJsonElement(
            """{"volumeStatus":{"volume":20,"maxVolume":50},"muteStatus":false}"""
        ) as JsonObject
        val second = LgProtocol.parseVolume(statusOnly)!!
        assertEquals(20, second.level)
        assertEquals(50, second.max)
        assertEquals(false, second.muted)

        val flat = json.parseToJsonElement("""{"volume":10}""") as JsonObject
        assertEquals(100, LgProtocol.parseVolume(flat)?.max)
        assertNull(LgProtocol.parseVolume(json.parseToJsonElement("""{"returnValue":false}""") as JsonObject))
        assertNull(LgProtocol.parseVolume(null))
    }

    @Test
    fun `only private ipv4 addresses are allowed`() {
        assertTrue(LanAddresses.isPrivateIpv4("192.168.1.11"))
        assertTrue(LanAddresses.isPrivateIpv4("10.0.0.2"))
        assertTrue(LanAddresses.isPrivateIpv4("172.16.4.4"))
        assertTrue(!LanAddresses.isPrivateIpv4("172.32.4.4"))
        assertTrue(!LanAddresses.isPrivateIpv4("8.8.8.8"))
        assertTrue(!LanAddresses.isPrivateIpv4("not-an-ip"))
    }

    private val kotlinx.serialization.json.JsonElement.jsonObject: JsonObject
        get() = this as JsonObject

    @Test
    fun `the interim prompt response keeps the register waiting`() {
        val interim = kotlinx.serialization.json.Json.parseToJsonElement(
            """{"type":"response","id":"register_0","payload":{"pairingType":"PROMPT","returnValue":true}}"""
        ) as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertEquals(
            LgProtocol.RegisterVerdict.WAITING,
            LgProtocol.registerVerdict(interim),
        )
    }

    @Test
    fun `registered and error frames end the register`() {
        fun parse(text: String) =
            kotlinx.serialization.json.Json.parseToJsonElement(text) as kotlinx.serialization.json.JsonObject
        org.junit.Assert.assertEquals(
            LgProtocol.RegisterVerdict.REGISTERED,
            LgProtocol.registerVerdict(parse("""{"type":"registered","payload":{"client-key":"k"}}""")),
        )
        org.junit.Assert.assertEquals(
            LgProtocol.RegisterVerdict.REFUSED,
            LgProtocol.registerVerdict(parse("""{"type":"error","error":"403 cancelled"}""")),
        )
        org.junit.Assert.assertEquals(
            LgProtocol.RegisterVerdict.REFUSED,
            LgProtocol.registerVerdict(parse("""{"type":"response","payload":{"returnValue":false}}""")),
        )
    }
}
