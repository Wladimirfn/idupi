package com.idupi.app.data.lan.shelly

import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRegistry
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Live status snapshot parsed from a local Shelly Gen1 or Gen2/Gen3 unit. */
data class ShellyStatus(
    val on: Boolean? = null,
    val brightness: Int? = null,
    val powerWatts: Double? = null,
    val temperatureC: Double? = null,
    val model: String? = null,
    val generation: Int? = null,
    val isLight: Boolean = false,
)

/**
 * Pure request builders and JSON parsers for Shelly local HTTP devices.
 *
 * Supports Gen2/Gen3 RPC (`/rpc/Switch.Set`, `/rpc/Light.Set`,
 * `/rpc/Shelly.GetStatus`, `/rpc/Shelly.GetDeviceInfo`) and Gen1 REST
 * (`/relay/0`, `/light/0`, `/status`) over local Wi-Fi with zero cloud calls.
 */
object ShellyProtocol {

    const val DRIVER_ID = "shelly"
    const val DEFAULT_PORT = 80

    private val json = Json { ignoreUnknownKeys = true }

    fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        val services = device.services.map(LanRegistry::normalizeService)
        if (services.any { it.startsWith("_shelly") }) return true
        val fields = listOfNotNull(
            device.name,
            device.manufacturer,
            device.model,
            device.txt["app"],
        )
        return fields.any { it.contains("shelly", ignoreCase = true) }
    }

    fun portOf(device: LanDevice): Int =
        device.ports.firstOrNull { it in 1..65535 } ?: DEFAULT_PORT

    fun isGen1Hint(device: LanDevice): Boolean =
        device.txt["gen"]?.trim() == "1"

    fun baseUrl(ip: String, port: Int = DEFAULT_PORT): String =
        if (port == DEFAULT_PORT) "http://$ip" else "http://$ip:$port"

    fun gen2SwitchSetUrl(ip: String, on: Boolean, port: Int = DEFAULT_PORT, id: Int = 0): String =
        "${baseUrl(ip, port)}/rpc/Switch.Set?id=$id&on=$on"

    fun gen2LightSetUrl(
        ip: String,
        on: Boolean,
        brightness: Int? = null,
        port: Int = DEFAULT_PORT,
        id: Int = 0,
    ): String {
        val briPart = brightness?.coerceIn(0, 100)?.let { "&brightness=$it" }.orEmpty()
        return "${baseUrl(ip, port)}/rpc/Light.Set?id=$id&on=$on$briPart"
    }

    fun gen2StatusUrl(ip: String, port: Int = DEFAULT_PORT): String =
        "${baseUrl(ip, port)}/rpc/Shelly.GetStatus"

    fun gen2DeviceInfoUrl(ip: String, port: Int = DEFAULT_PORT): String =
        "${baseUrl(ip, port)}/rpc/Shelly.GetDeviceInfo"

    fun gen1RelayUrl(ip: String, on: Boolean, port: Int = DEFAULT_PORT, id: Int = 0): String =
        "${baseUrl(ip, port)}/relay/$id?turn=${if (on) "on" else "off"}"

    fun gen1LightUrl(
        ip: String,
        on: Boolean,
        brightness: Int? = null,
        port: Int = DEFAULT_PORT,
        id: Int = 0,
    ): String {
        val briPart = brightness?.coerceIn(0, 100)?.let { "&brightness=$it" }.orEmpty()
        return "${baseUrl(ip, port)}/light/$id?turn=${if (on) "on" else "off"}$briPart"
    }

    fun gen1StatusUrl(ip: String, port: Int = DEFAULT_PORT): String =
        "${baseUrl(ip, port)}/status"

    /** Parses Gen2/Gen3 `/rpc/Shelly.GetStatus` (and optional `/rpc/Shelly.GetDeviceInfo`). */
    fun parseGen2Status(statusJson: String, infoJson: String? = null): ShellyStatus? {
        val root = parseObject(statusJson) ?: return null
        val light = root["light:0"] as? JsonObject
        val sw = root["switch:0"] as? JsonObject
        val component = light ?: sw ?: return null
        val isLight = light != null

        val on = component["output"]?.jsonPrimitive?.booleanOrNull
        val brightness = component["brightness"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 100)
        val apower = component["apower"]?.jsonPrimitive?.doubleOrNull
        val tempC = (component["temperature"] as? JsonObject)
            ?.get("tC")?.jsonPrimitive?.doubleOrNull

        val info = infoJson?.let(::parseObject)
        val model = info?.get("app")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
            ?: info?.get("model")?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val gen = info?.get("gen")?.jsonPrimitive?.intOrNull ?: 2

        return ShellyStatus(
            on = on,
            brightness = brightness,
            powerWatts = apower,
            temperatureC = tempC,
            model = model,
            generation = gen,
            isLight = isLight,
        )
    }

    /** Parses Gen1 `/status` JSON (`relays`, `lights`, `meters`). */
    fun parseGen1Status(statusJson: String): ShellyStatus? {
        val root = parseObject(statusJson) ?: return null
        val firstLight = runCatching { root["lights"]?.jsonArray?.firstOrNull()?.jsonObject }
            .getOrNull()
        val firstRelay = runCatching { root["relays"]?.jsonArray?.firstOrNull()?.jsonObject }
            .getOrNull()
        val component = firstLight ?: firstRelay ?: return null
        val isLight = firstLight != null

        val on = component["ison"]?.jsonPrimitive?.booleanOrNull
        val brightness = component["brightness"]?.jsonPrimitive?.intOrNull?.coerceIn(0, 100)
        val meterPower = runCatching {
            root["meters"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("power")?.jsonPrimitive?.doubleOrNull
        }.getOrNull()
        val tempC = root["temperature"]?.jsonPrimitive?.doubleOrNull

        return ShellyStatus(
            on = on,
            brightness = brightness,
            powerWatts = meterPower,
            temperatureC = tempC,
            generation = 1,
            isLight = isLight,
        )
    }

    fun formatInfo(name: String, status: ShellyStatus): String {
        val parts = mutableListOf<String>()
        val header = buildString {
            append("Shelly «$name»")
            status.model?.let { append(" ($it)") }
            status.generation?.let { append(" Gen$it") }
        }
        parts += header
        status.on?.let { parts += if (it) "encendido" else "apagado" }
        status.brightness?.let { parts += "brillo $it%" }
        status.powerWatts?.let { watts ->
            parts += String.format(Locale.US, "%.1f W", watts)
        }
        return parts.joinToString(" · ") + "."
    }

    private fun parseObject(raw: String): JsonObject? {
        if (raw.isBlank()) return null
        return runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
    }
}
