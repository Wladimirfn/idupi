package com.idupi.app.data.lan.samsung

import com.idupi.app.data.lan.LanAction
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Samsung Tizen WebSocket request builders and token parsing (T3). */
class SamsungProtocolTest {

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.content

    @Test
    fun `websocket url carries the base64 name and token`() {
        val plain = SamsungProtocol.websocketUrl("192.168.1.30")
        assertTrue(plain.startsWith("wss://192.168.1.30:8002/api/v2/channels/samsung.remote.control?"))
        assertTrue(plain.contains("name=SURVUEk%3D"))
        assertFalse(plain.contains("&token="))

        val withToken = SamsungProtocol.websocketUrl("192.168.1.30", "abc 123")
        assertTrue(withToken.contains("&token=abc+123"))
    }

    @Test
    fun `key message is the public remote control shape`() {
        val message = Json.parseToJsonElement(SamsungProtocol.keyMessage("KEY_HOME")).jsonObject
        assertEquals("ms.remote.control", message.text("method"))
        val params = message["params"]!!.jsonObject
        assertEquals("Click", params.text("Cmd"))
        assertEquals("KEY_HOME", params.text("DataOfCmd"))
        assertEquals("false", params.text("Option"))
        assertEquals("SendRemoteKey", params.text("TypeOfRemote"))
    }

    @Test
    fun `launch emits ed apps launch`() {
        val message = Json.parseToJsonElement(
            SamsungProtocol.launchMessage("111299001912")
        ).jsonObject
        assertEquals("ms.channel.emit", message.text("method"))
        val params = message["params"]!!.jsonObject
        assertEquals("ed.apps.launch", params.text("event"))
        assertEquals("host", params.text("to"))
        assertEquals("111299001912", params["data"]!!.jsonObject.text("appId"))
    }

    @Test
    fun `connect event token is parsed`() {
        val token = SamsungProtocol.parseConnectToken(
            """{"event":"ms.channel.connect","data":{"token":"abc123","id":"x"}}"""
        )
        assertEquals("abc123", token)
        assertTrue(SamsungProtocol.isConnectEvent("""{"event":"ms.channel.connect"}"""))
        assertFalse(SamsungProtocol.isConnectEvent("""{"event":"ms.channel.unauthorized"}"""))
        assertNull(SamsungProtocol.parseConnectToken("""{"event":"ms.error"}"""))
        assertNull(SamsungProtocol.parseConnectToken("no json"))
    }

    @Test
    fun `key map and app ids follow the contract`() {
        assertEquals("KEY_POWER", SamsungProtocol.KEYS[LanAction.PowerOff])
        assertEquals("KEY_VOLUP", SamsungProtocol.KEYS[LanAction.VolumeUp()])
        assertEquals("KEY_VOLDOWN", SamsungProtocol.KEYS[LanAction.VolumeDown()])
        assertEquals("KEY_MUTE", SamsungProtocol.KEYS[LanAction.MuteOn])
        assertEquals("KEY_RETURN", SamsungProtocol.KEYS[LanAction.Back])
        assertEquals("KEY_ENTER", SamsungProtocol.KEYS[LanAction.Ok])
        assertEquals("KEY_PAUSE", SamsungProtocol.KEYS[LanAction.Pause])
        assertNull(SamsungProtocol.KEYS[LanAction.Menu])
        assertEquals("111299001912", SamsungProtocol.appIdFor("YouTube"))
        assertEquals("3201907018807", SamsungProtocol.appIdFor("netflix"))
        assertNull(SamsungProtocol.appIdFor("Plex"))
    }

    private val kotlinx.serialization.json.JsonElement.jsonObject: JsonObject
        get() = this as JsonObject
}
