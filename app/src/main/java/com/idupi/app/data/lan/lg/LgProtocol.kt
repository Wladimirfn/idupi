package com.idupi.app.data.lan.lg

import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanRegistry
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Audio state from `ssap://audio/getVolume`. */
data class LgVolume(val level: Int, val max: Int, val muted: Boolean)

/** One app the TV reports through `com.webos.applicationManager/listApps`. */
data class LgApp(val id: String, val title: String)

/**
 * Pure LG webOS SSAP protocol pieces (lan-devices T1): the register manifest,
 * request envelopes, pointer-socket button text, app-id mapping, input ids and
 * the Wake-on-LAN packet.
 *
 * Keeping the JSON here means the driver only moves bytes, and the request
 * shapes are tested on the JVM without a TV.
 */
object LgProtocol {

    const val DRIVER_ID = "lg-webos"
    const val REQUEST_TIMEOUT_MS = 5_000L
    const val PAIR_TIMEOUT_MS = 60_000L

    /** webOS IME channel (C4); the TV must have its on-screen keyboard open. */
    const val IME_URI = "ssap://com.webos.service.ime/registerRemoteKeyboard"

    /** What one message received after `register` means for the handshake. */
    enum class RegisterVerdict { REGISTERED, WAITING, REFUSED }

    /**
     * The TV answers a first-time `register` with an interim
     * `{"type":"response","payload":{"pairingType":"PROMPT","returnValue":true}}`
     * while it shows the allow prompt, and only sends `registered` (with the
     * client-key) once the owner accepts. Treating that interim response as a
     * refusal made "Vincular" fail before the owner could accept (live,
     * 2026-11-28: `register refused type=response` four times).
     */
    fun registerVerdict(message: JsonObject): RegisterVerdict {
        val type = (message["type"] as? JsonPrimitive)?.contentOrNull
        if (type == "registered") return RegisterVerdict.REGISTERED
        if (type == "response") {
            val payload = message["payload"] as? JsonObject
            val returnValue = (payload?.get("returnValue") as? JsonPrimitive)?.contentOrNull
            if (returnValue != "false") return RegisterVerdict.WAITING
        }
        return RegisterVerdict.REFUSED
    }

    /** Permissions the Design grants to IDUPI on the TV. */
    val PERMISSIONS = listOf(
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

    val KNOWN_APP_IDS: Map<String, String> = mapOf(
        "youtube" to "youtube.leanback.v4",
        "netflix" to "netflix",
        "navegador" to "com.webos.app.browser",
        "navegador web" to "com.webos.app.browser",
        "browser" to "com.webos.app.browser",
        "amazon" to "amazon",
        "prime video" to "amazon",
        "prime" to "amazon",
        "spotify" to "spotify-beehive",
    )

    private val json = Json

    fun registerMessage(clientKey: String? = null): String = buildJsonObject {
        put("id", "register_0")
        put("type", "register")
        putJsonObject("payload") {
            put("forcePairing", false)
            put("pairingType", "PROMPT")
            if (!clientKey.isNullOrBlank()) put("client-key", clientKey)
            put("manifest", manifest())
        }
    }.toString()

    fun requestMessage(
        id: String,
        uri: String,
        payload: JsonObject = JsonObject(emptyMap()),
    ): String = buildJsonObject {
        put("id", id)
        put("type", "request")
        put("uri", uri)
        put("payload", payload)
    }.toString()

    fun manifest(): JsonObject = buildJsonObject {
        put("manifestVersion", 1)
        put("appVersion", "1.0")
        putJsonObject("signed") {
            put("created", "20261128")
            put("appId", "com.idupi.app")
            put("vendorId", "com.idupi")
            putJsonObject("localizedAppNames") { put("", "IDUPI") }
            putJsonObject("localizedVendorNames") { put("", "IDUPI") }
            put("permissions", buildJsonArray { PERMISSIONS.forEach { add(JsonPrimitive(it)) } })
        }
        put("permissions", buildJsonArray { PERMISSIONS.forEach { add(JsonPrimitive(it)) } })
    }

    /** The pointer socket expects this non-JSON text, trailing blank line included. */
    fun buttonMessage(name: String): String = "type:button\nname:$name\n\n"

    fun launchPayload(appId: String): JsonObject = buildJsonObject { put("id", appId) }

    fun openUrlPayload(url: String): JsonObject = buildJsonObject { put("target", url) }

    fun inputPayload(inputId: String): JsonObject = buildJsonObject { put("inputId", inputId) }

    /**
     * The webOS IME session (C4). `registerRemoteKeyboard` takes no payload;
     * the TV accepts text for the field whose on-screen keyboard is open.
     */
    fun imeRegisterPayload(): JsonObject = JsonObject(emptyMap())

    /**
     * `insertText` types [text] at the cursor of the focused field;
     * `replace: 0` appends instead of replacing (same shape webOS clients use).
     */
    fun imeInsertTextPayload(text: String): JsonObject =
        buildJsonObject {
            put("text", text)
            put("replace", 0)
        }

    /** `deleteCharacters` removes [count] characters before the cursor. */
    fun imeDeletePayload(count: Int): JsonObject =
        buildJsonObject { put("count", count.coerceIn(1, 100)) }

    /** `sendEnterKey` confirms the current field (search boxes, forms). */
    fun imeEnterPayload(): JsonObject = buildJsonObject { put("type", "enter") }

    fun setVolumePayload(value: Int): JsonObject = buildJsonObject { put("volume", value) }

    fun setMutePayload(muted: Boolean): JsonObject = buildJsonObject { put("mute", muted) }

    fun toastPayload(message: String): JsonObject = buildJsonObject { put("message", message) }

    fun systemInfoPayload(): JsonObject = buildJsonObject {
        put("keys", buildJsonArray {
            add(JsonPrimitive("modelName"))
            add(JsonPrimitive("firmwareVersion"))
            add(JsonPrimitive("sdkVersion"))
        })
    }

    /** Known app by Spanish/English name, or the query itself when it is an id. */
    fun appIdFor(query: String): String? {
        val raw = query.trim()
        if (raw.isEmpty()) return null
        val known = KNOWN_APP_IDS[key(raw)]
        if (known != null) return known
        // A dotted value is already a package/app id the TV reported.
        return raw.takeIf { it.contains('.') && !it.contains(' ') }
    }

    /** The pointer-socket button for a key action, or null for non-key actions. */
    fun buttonFor(action: LanAction): String? = when (action) {
        LanAction.Home -> "HOME"
        LanAction.Back -> "BACK"
        LanAction.Up -> "UP"
        LanAction.Down -> "DOWN"
        LanAction.Left -> "LEFT"
        LanAction.Right -> "RIGHT"
        LanAction.Ok -> "ENTER"
        LanAction.Play -> "PLAY"
        LanAction.Pause -> "PAUSE"
        LanAction.Menu -> "MENU"
        LanAction.Info -> "INFO"
        // webOS names its search key SEARCH; it opens the launcher's search.
        LanAction.TvSearch -> "SEARCH"
        else -> null
    }

    /** webOS input ids for the common names; anything else is passed through. */
    fun inputId(name: String): String {
        val raw = name.trim()
        val normalized = key(raw)
        return when {
            raw.contains('.') -> raw
            HDMI.matches(normalized) -> "com.webos.app.hdmi${HDMI.find(normalized)!!.groupValues[1]}"
            normalized == "tv" || normalized == "live" || normalized == "antena" ->
                "com.webos.app.livetv"
            else -> raw
        }
    }

    fun parseApps(element: JsonElement?): List<LgApp> {
        val array = element as? JsonArray ?: return emptyList()
        return array.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            val id = (obj["id"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val title = (obj["title"] as? JsonPrimitive)?.contentOrNull.orEmpty()
            LgApp(id = id, title = title)
        }
    }

    /** Fuzzy app match by title or id; null when nothing plausible matches. */
    fun matchApp(query: String, apps: List<LgApp>): String? {
        val wanted = key(query)
        if (wanted.isEmpty()) return null
        val scored = apps.mapNotNull { app ->
            val title = key(app.title)
            val id = key(app.id)
            val score = when {
                title == wanted || key(app.id) == wanted -> 1.0
                title.startsWith(wanted) || id.startsWith(wanted) -> 0.9
                title.contains(wanted) || id.contains(wanted) -> 0.8
                wanted.contains(title) && title.isNotEmpty() -> 0.7
                else -> 0.0
            }
            if (score == 0.0) null else app to score
        }.sortedByDescending { it.second }
        return scored.firstOrNull()?.first?.id
    }

    /**
     * Wake-on-LAN magic packet: six 0xFF bytes then the MAC sixteen times.
     * Null when [mac] is not a readable MAC.
     */
    fun magicPacket(mac: String): ByteArray? =
        com.idupi.app.data.lan.WakeOnLan.magicPacket(mac)

    /**
     * Parses the getVolume payload: `volumeStatus.volume` (or `volume`) and
     * `muteStatus`. The max is `volumeStatus.maxVolume` when present, else 100.
     */
    fun parseVolume(payload: JsonObject?): LgVolume? {
        if (payload == null) return null
        if ((payload["returnValue"] as? JsonPrimitive)?.booleanOrNull == false) return null
        val status = payload["volumeStatus"] as? JsonObject
        fun int(key: String, source: JsonObject?): Int? =
            (source?.get(key) as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                ?: (payload[key] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
        val level = int("volume", status) ?: return null
        val max = int("maxVolume", status)?.takeIf { it > 0 } ?: 100
        val muted = when (val value = payload["muteStatus"] as? JsonPrimitive) {
            null -> false
            else -> value.booleanOrNull
                ?: (value.contentOrNull?.lowercase(Locale.ROOT) == "true")
        }
        return LgVolume(level = level.coerceIn(0, max), max = max, muted = muted)
    }

    /** First MAC-shaped string found under [element] (network interface info). */
    fun findMac(element: JsonElement?): String? = when (element) {
        is JsonPrimitive ->
            if (element.isString) LanRegistry.macOrNull(element.contentOrNull) else null
        is JsonObject -> element.values.firstNotNullOfOrNull { findMac(it) }
        is JsonArray -> element.firstNotNullOfOrNull { findMac(it) }
        else -> null
    }

    fun clientKeyOf(registered: JsonElement?): String? =
        (registered as? JsonObject)
            ?.get("payload")
            ?.let { it as? JsonObject }
            ?.get("client-key")
            ?.let { it as? JsonPrimitive }
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    private fun key(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val HDMI = Regex("^hdmi ?(\\d)$")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
}
