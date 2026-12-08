package com.idupi.app.data.lan.samsung

import com.idupi.app.data.lan.LanAction
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Samsung Tizen remote-control protocol (lan-devices T3): the public WebSocket
 * API on 8002, JSON messages built as the community protocol documents them.
 */
object SamsungProtocol {

    const val DRIVER_ID = "samsung-tizen"
    const val PORT = 8002
    const val CLIENT_NAME = "IDUPI"

    val KEYS: Map<LanAction, String> = mapOf(
        LanAction.PowerOff to "KEY_POWER",
        LanAction.VolumeUp() to "KEY_VOLUP",
        LanAction.VolumeDown() to "KEY_VOLDOWN",
        LanAction.MuteOn to "KEY_MUTE",
        LanAction.MuteOff to "KEY_MUTE",
        LanAction.Home to "KEY_HOME",
        LanAction.Back to "KEY_RETURN",
        LanAction.Up to "KEY_UP",
        LanAction.Down to "KEY_DOWN",
        LanAction.Left to "KEY_LEFT",
        LanAction.Right to "KEY_RIGHT",
        LanAction.Ok to "KEY_ENTER",
        LanAction.Play to "KEY_PLAY",
        LanAction.Pause to "KEY_PAUSE",
        // Tizen's search key (C4) opens the hub's search field.
        LanAction.TvSearch to "KEY_SEARCH",
    )

    val APP_IDS: Map<String, String> = mapOf(
        "youtube" to "111299001912",
        "netflix" to "3201907018807",
    )

    val supportedNames: List<String> = listOf("YouTube", "Netflix")

    fun websocketUrl(ip: String, token: String? = null): String {
        val name = URLEncoder.encode(
            Base64.getEncoder().encodeToString(CLIENT_NAME.toByteArray(Charsets.UTF_8)),
            Charsets.UTF_8.name(),
        )
        val base = "wss://$ip:$PORT/api/v2/channels/samsung.remote.control?name=$name"
        if (token.isNullOrBlank()) return base
        val encoded = URLEncoder.encode(token, Charsets.UTF_8.name())
        return "$base&token=$encoded"
    }

    fun keyMessage(key: String): String = buildJsonObject {
        put("method", "ms.remote.control")
        putJsonObject("params") {
            put("Cmd", "Click")
            put("DataOfCmd", key)
            put("Option", "false")
            put("TypeOfRemote", "SendRemoteKey")
        }
    }.toString()

    fun launchMessage(appId: String): String = buildJsonObject {
        put("method", "ms.channel.emit")
        putJsonObject("params") {
            put("event", "ed.apps.launch")
            put("to", "host")
            putJsonObject("data") { put("appId", appId) }
        }
    }.toString()

    /** Token from `ms.channel.connect.data.token`; null for any other message. */
    fun parseConnectToken(text: String): String? {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return null
        if ((root["event"] as? JsonPrimitive)?.contentOrNull != "ms.channel.connect") return null
        val data = root["data"] as? JsonObject ?: return null
        return (data["token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    }

    fun isConnectEvent(text: String): Boolean {
        val root = runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
            ?: return false
        return (root["event"] as? JsonPrimitive)?.contentOrNull == "ms.channel.connect"
    }

    fun appIdFor(query: String): String? = APP_IDS[key(query)]

    private fun key(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
}
