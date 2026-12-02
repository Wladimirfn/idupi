package com.idupi.app.data.lan.wled

import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRegistry
import kotlin.math.roundToInt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Current state returned by `GET /json/state`. */
data class WledState(
    val on: Boolean,
    val brightness: Int,
    val presetId: Int? = null,
) {
    val brightnessPercent: Int
        get() = WledProtocol.brightnessToPercent(brightness)
}

/** Hardware metadata returned by `GET /json/info`. */
data class WledInfo(
    val name: String? = null,
    val version: String? = null,
    val ledCount: Int? = null,
)

/**
 * Pure request builders and JSON parsers for WLED open-source LED controllers.
 *
 * Speaks WLED's local JSON API (`/json/state` and `/json/info`) directly over
 * Wi-Fi with zero pairing or cloud account.
 */
object WledProtocol {

    const val DRIVER_ID = "wled"
    const val DEFAULT_PORT = 80
    const val MIN_PRESET = 1
    const val MAX_PRESET = 250

    private val json = Json { ignoreUnknownKeys = true }
    private val PRESET_REGEX = Regex("(?:preset|ps|p)?\\s*#?(\\d{1,3})", RegexOption.IGNORE_CASE)

    fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        val services = device.services.map(LanRegistry::normalizeService)
        if (services.any { it.startsWith("_wled") }) return true
        return listOfNotNull(device.name, device.manufacturer, device.model)
            .any { it.contains("wled", ignoreCase = true) }
    }

    fun portOf(device: LanDevice): Int =
        device.ports.firstOrNull { it in 1..65535 } ?: DEFAULT_PORT

    fun baseUrl(ip: String, port: Int = DEFAULT_PORT): String =
        if (port == DEFAULT_PORT) "http://$ip" else "http://$ip:$port"

    fun stateUrl(ip: String, port: Int = DEFAULT_PORT): String =
        "${baseUrl(ip, port)}/json/state"

    fun infoUrl(ip: String, port: Int = DEFAULT_PORT): String =
        "${baseUrl(ip, port)}/json/info"

    fun percentToBrightness(percent: Int): Int =
        ((percent.coerceIn(0, 100) / 100.0) * 255.0).roundToInt().coerceIn(0, 255)

    fun brightnessToPercent(brightness: Int): Int =
        ((brightness.coerceIn(0, 255) / 255.0) * 100.0).roundToInt().coerceIn(0, 100)

    fun powerPayload(on: Boolean): String = buildJsonObject {
        put("on", on)
    }.toString()

    fun brightnessPayload(percent: Int): String {
        val clamped = percent.coerceIn(0, 100)
        return buildJsonObject {
            put("on", clamped > 0)
            put("bri", percentToBrightness(clamped))
        }.toString()
    }

    fun presetPayload(presetId: Int): String = buildJsonObject {
        put("on", true)
        put("ps", presetId.coerceIn(MIN_PRESET, MAX_PRESET))
    }.toString()

    /** Parses a preset number from `"2"`, `"preset 4"`, `"p12"`, or `"#3"`. */
    fun parsePresetId(query: String): Int? {
        val match = PRESET_REGEX.matchEntire(query.trim()) ?: return null
        return match.groupValues[1].toIntOrNull()?.takeIf { it in MIN_PRESET..MAX_PRESET }
    }

    fun parseState(raw: String): WledState? {
        val root = parseObject(raw) ?: return null
        val on = root["on"]?.jsonPrimitive?.booleanOrNull ?: return null
        val bri = root["bri"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 255) ?: 0
        val preset = root["ps"]?.jsonPrimitive?.intOrNull?.takeIf { it in MIN_PRESET..MAX_PRESET }
        return WledState(on = on, brightness = bri, presetId = preset)
    }

    fun parseInfo(raw: String): WledInfo? {
        val root = parseObject(raw) ?: return null
        val name = root["name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val version = root["ver"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val leds = (root["leds"] as? JsonObject)?.get("count")?.jsonPrimitive?.intOrNull
        if (name == null && version == null && leds == null) return null
        return WledInfo(name = name, version = version, ledCount = leds)
    }

    fun formatInfo(fallbackName: String, info: WledInfo?, state: WledState?): String {
        val label = info?.name ?: fallbackName
        val details = buildList {
            info?.version?.let { add("v$it") }
            info?.ledCount?.let { add("$it LEDs") }
        }.joinToString(", ")
        val statePart = state?.let {
            if (it.on) "encendida al ${it.brightnessPercent}%" else "apagada"
        }
        return buildString {
            append("WLED «$label»")
            if (details.isNotEmpty()) append(" ($details)")
            if (statePart != null) append(" · $statePart")
            append(".")
        }
    }

    private fun parseObject(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
    }
}
