package com.idupi.app.data.xiaomi.miio

import com.idupi.app.data.xiaomi.home.XiaomiLanDevices
import com.idupi.app.data.xiaomi.home.XiaomiLanIds
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.serialization.json.JsonPrimitive
import java.text.Normalizer
import java.util.Locale

/** One `devices list` row for a Xiaomi device. */
data class XiaomiRow(
    val lanId: String,
    val name: String,
    val model: String,
    val ip: String,
    val cloudOnly: Boolean,
    val controls: String,
)

data class XiaomiCommandResult(val ok: Boolean, val text: String) {
    companion object {
        fun failure(text: String) = XiaomiCommandResult(false, text)
        fun success(text: String) = XiaomiCommandResult(true, text)
    }
}

/**
 * The `devices` command surface for Xiaomi devices (T2), shared by the phone
 * executor and tested with a fake miIO client.
 *
 * Actions follow the server vocabulary: `power`/`power_on`/`power_off`, `mode`,
 * `fan_level`, `brightness`, `target_temperature`, `action`, `info`; `get`
 * reads sensors. Values come from the device spec, never guessed.
 */
class XiaomiDeviceCommands(
    private val stored: () -> List<XiaomiStoredDevice>,
    private val controller: XiaomiDeviceController,
    private val specs: MiotSpecRepository,
) {

    fun deviceFor(lanId: String): XiaomiStoredDevice? {
        val did = XiaomiLanIds.didOf(lanId) ?: return null
        return stored().firstOrNull { it.did == did }
    }

    /** One row per imported Wi-Fi device with the controls the agent can send. */
    suspend fun rows(): List<XiaomiRow> {
        val devices = stored().filter(XiaomiLanDevices::isWifi)
        if (devices.isEmpty()) return emptyList()
        return devices.map { device ->
            val cloudOnly = XiaomiLanDevices.isCloudOnly(device)
            // Cached first: after the owner opens the card once, `devices list`
            // is pure disk. A cold cache costs one spec fetch, then a month of
            // no network.
            val doc = specs.cached(device.model)
                ?: if (cloudOnly) null else specs.instance(device.model)
            val model = doc?.let(MiotMapper::map)
            XiaomiRow(
                lanId = XiaomiLanIds.of(device.did),
                name = device.name.ifBlank { device.model },
                model = device.model,
                ip = device.ip,
                cloudOnly = cloudOnly,
                controls = if (cloudOnly || model == null) "-" else controlsSummary(model),
            )
        }
    }

    suspend fun doAction(lanId: String, action: String, value: String?): XiaomiCommandResult {
        val device = deviceFor(lanId)
            ?: return XiaomiCommandResult.failure("No conozco ese equipo Xiaomi.")
        val state = controller.snapshot(device)
        if (state.cloudOnly) {
            return XiaomiCommandResult.failure(
                "«${device.name}»: ${XiaomiDeviceController.CLOUD_ONLY}.",
            )
        }
        val model = state.model
        if (model == null || (state.message != null && state.values.isEmpty())) {
            return XiaomiCommandResult.failure(
                state.message ?: "No pude leer «${device.name}».",
            )
        }
        val verb = action.trim().lowercase(Locale.ROOT)
        return when (verb) {
            "power", "power_on", "power_off" -> {
                val control = model.control(MiotControlKind.POWER)
                    ?: return unsupported(device, "encender o apagar")
                val parsed = when (verb) {
                    "power_on" -> JsonPrimitive(true)
                    "power_off" -> JsonPrimitive(false)
                    else -> {
                        val raw = value ?: return XiaomiCommandResult.failure("Falta on u off.")
                        MiotValues.parse(control, raw)
                            ?: return XiaomiCommandResult.failure("Usa on u off.")
                    }
                }
                write(device, model, control, parsed)
            }
            "mode" -> enumControl(device, model, MiotControlKind.MODE, value, "el modo")
            "fan_level" -> enumControl(device, model, MiotControlKind.FAN_LEVEL, value, "el nivel")
            "brightness" -> rangeControl(device, model, MiotControlKind.BRIGHTNESS, value, "el brillo")
            "target_temperature" -> rangeControl(
                device,
                model,
                MiotControlKind.TARGET_TEMPERATURE,
                value,
                "la temperatura",
            )
            "action" -> {
                val name = value?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return XiaomiCommandResult.failure("Falta el nombre de la orden.")
                val control = model.action(name) ?: model.actions.firstOrNull {
                    it.slug.equals(name, ignoreCase = true) ||
                        normalize(it.label) == normalize(name)
                }
                    ?: return XiaomiCommandResult.failure(
                        "No conozco esa orden. Usa: " +
                            model.actions.joinToString(", ") { it.slug }.ifEmpty { "ninguna" } +
                            ".",
                    )
                val result = controller.run(device, control)
                XiaomiCommandResult(result.ok, result.text)
            }
            "info" -> XiaomiCommandResult.success(infoText(device, model, state))
            else -> XiaomiCommandResult.failure(
                "Para un equipo Xiaomi usa: power, mode, fan_level, brightness, " +
                    "target_temperature, action o info.",
            )
        }
    }

    suspend fun sensors(lanId: String, sensor: String?): XiaomiCommandResult {
        val device = deviceFor(lanId)
            ?: return XiaomiCommandResult.failure("No conozco ese equipo Xiaomi.")
        val state = controller.snapshot(device)
        if (state.cloudOnly) {
            return XiaomiCommandResult.failure(
                "«${device.name}»: ${XiaomiDeviceController.CLOUD_ONLY}.",
            )
        }
        val model = state.model ?: return XiaomiCommandResult.failure(
            state.message ?: "No pude leer «${device.name}».",
        )
        if (state.values.isEmpty()) {
            return XiaomiCommandResult.failure(
                state.message ?: "«${device.name}» no reporta valores.",
            )
        }
        val available = model.sensors.filter { state.values.containsKey(it.propertyKey) }
        if (available.isEmpty()) {
            return XiaomiCommandResult.failure("«${device.name}» no reporta sensores.")
        }
        val query = sensor?.trim()?.takeIf { it.isNotEmpty() }
        if (query == null) {
            return XiaomiCommandResult.success(
                available.joinToString("\n") { control ->
                    "${control.kind.key}=" + (MiotValues.display(control, state.values[control.propertyKey]) ?: "-")
                },
            )
        }
        val control = available.firstOrNull { matchesSensor(it, query) }
            ?: return XiaomiCommandResult.failure(
                "No conozco el sensor «$query». Usa: " +
                    available.joinToString(", ") { it.kind.key } + ".",
            )
        return XiaomiCommandResult.success(
            "${control.kind.key}=" + (MiotValues.display(control, state.values[control.propertyKey]) ?: "-"),
        )
    }

    /** `power=on|off;mode=0:Automático,...;sensors=...;actions=...` */
    fun controlsSummary(model: MiotDevice): String {
        val parts = mutableListOf<String>()
        model.control(MiotControlKind.POWER)?.let { parts += "power=on|off" }
        for (kind in ENUM_KINDS) {
            val control = model.control(kind) ?: continue
            val values = when {
                control.options.isNotEmpty() ->
                    control.options.joinToString(",") { "${it.value}:${it.label}" }
                control.range != null -> rangeLabel(control)
                else -> continue
            }
            parts += "${kind.key}=$values"
        }
        for (kind in RANGE_KINDS) {
            val control = model.control(kind) ?: continue
            parts += "${kind.key}=" + (control.range?.let { rangeLabel(control) } ?: "valor")
        }
        if (model.sensors.isNotEmpty()) {
            parts += "sensors=" + model.sensors.joinToString(",") { it.slug }
        }
        if (model.actions.isNotEmpty()) {
            parts += "actions=" + model.actions.joinToString(",") { it.slug }
        }
        return parts.joinToString(";")
    }

    private suspend fun enumControl(
        device: XiaomiStoredDevice,
        model: MiotDevice,
        kind: MiotControlKind,
        value: String?,
        what: String,
    ): XiaomiCommandResult {
        val control = model.control(kind) ?: return unsupported(device, what)
        val raw = value ?: return XiaomiCommandResult.failure("Falta el valor de $what.")
        val parsed = MiotValues.parse(control, raw) ?: return XiaomiCommandResult.failure(
            "Valor inválido. Usa: " + valuesHint(control) + ".",
        )
        return write(device, model, control, parsed)
    }

    private suspend fun rangeControl(
        device: XiaomiStoredDevice,
        model: MiotDevice,
        kind: MiotControlKind,
        value: String?,
        what: String,
    ): XiaomiCommandResult {
        val control = model.control(kind) ?: return unsupported(device, what)
        val raw = value ?: return XiaomiCommandResult.failure("Falta el valor de $what.")
        val parsed = MiotValues.parse(control, raw) ?: return XiaomiCommandResult.failure(
            "Valor inválido. Usa: " + valuesHint(control) + ".",
        )
        return write(device, model, control, parsed)
    }

    private suspend fun write(
        device: XiaomiStoredDevice,
        model: MiotDevice,
        control: MiotControl,
        value: kotlinx.serialization.json.JsonElement,
    ): XiaomiCommandResult {
        val result = controller.write(device, model, control, value)
        return XiaomiCommandResult(result.ok, result.text)
    }

    private fun valuesHint(control: MiotControl): String = when {
        control.options.isNotEmpty() ->
            control.options.joinToString(", ") { "${it.value} (${it.label})" }
        control.range != null -> rangeLabel(control)
        control.format == "bool" -> "on u off"
        else -> "un número"
    }

    private fun rangeLabel(control: MiotControl): String {
        val range = control.range ?: return "un número"
        val min = MiotValues.formatNumber(range.min)
        val max = MiotValues.formatNumber(range.max)
        val step = if (range.step != 1.0) " de ${MiotValues.formatNumber(range.step)}" else ""
        return "$min a $max$step"
    }

    private fun unsupported(device: XiaomiStoredDevice, what: String): XiaomiCommandResult =
        XiaomiCommandResult.failure("«${device.name}» no tiene control de $what.")

    private fun matchesSensor(control: MiotControl, query: String): Boolean {
        val target = normalize(query)
        if (normalize(control.kind.key) == target) return true
        if (normalize(control.slug) == target) return true
        if (normalize(control.label) == target) return true
        return ALIASES[target]?.let { normalize(it) == normalize(control.slug) } == true
    }

    private fun infoText(
        device: XiaomiStoredDevice,
        model: MiotDevice,
        state: XiaomiState,
    ): String {
        val lines = mutableListOf("«${device.name}» (${device.model})")
        val power = model.control(MiotControlKind.POWER)?.let { control ->
            state.values[control.propertyKey]?.let { MiotValues.display(control, it) }
        }
        val mode = model.control(MiotControlKind.MODE)?.let { control ->
            state.values[control.propertyKey]?.let { MiotValues.display(control, it) }
        }
        if (power != null) lines += "power=$power"
        if (mode != null) lines += "mode=$mode"
        for (control in model.sensors) {
            val value = state.values[control.propertyKey] ?: continue
            lines += "${control.kind.key}=" + (MiotValues.display(control, value) ?: "-")
        }
        return lines.joinToString("\n")
    }

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING, "")
            .replace(NON_WORD, " ")
            .trim()

    private companion object {
        val ENUM_KINDS = listOf(
            MiotControlKind.MODE,
            MiotControlKind.FAN_LEVEL,
            MiotControlKind.BRIGHTNESS,
            MiotControlKind.COLOR_TEMPERATURE,
        )
        val RANGE_KINDS = listOf(
            MiotControlKind.TARGET_TEMPERATURE,
        )
        val ALIASES = mapOf(
            "humidity" to "relative-humidity",
            "humedad" to "relative-humidity",
            "pm25" to "pm2.5-density",
            "pm2 5" to "pm2.5-density",
            "air quality" to "air-quality",
            "calidad del aire" to "air-quality",
            "filter" to "filter-life-level",
            "filtro" to "filter-life-level",
            "filter life" to "filter-life-level",
            "battery" to "battery-level",
            "bateria" to "battery-level",
        )
        val COMBINING = Regex("\\p{Mn}+")
        val NON_WORD = Regex("[^a-z0-9]+")
    }
}
