package com.idupi.app.data.xiaomi.miio

import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull

/** What a MiOT device is, from the device URN slug (never from its name). */
enum class MiotDeviceClass(val slug: String, val label: String) {
    AIR_PURIFIER("air-purifier", "Purificador"),
    AIR_CONDITIONER("air-conditioner", "Aire acondicionado"),
    AIR_FRESHENER("air-freshener", "Purificador"),
    HUMIDIFIER("humidifier", "Humidificador"),
    LIGHT("light", "Luz"),
    OUTLET("outlet", "Enchufe"),
    SWITCH("switch", "Interruptor"),
    FAN("fan", "Ventilador"),
    HEATER("heater", "Calentador"),
    COOKER("cooker", "Cocina"),
    UNKNOWN("", "Equipo Xiaomi"),
    ;

    companion object {
        fun fromSlug(slug: String?): MiotDeviceClass =
            entries.firstOrNull { it.slug.isNotEmpty() && it.slug == slug } ?: UNKNOWN
    }
}

/** Semantic control families the app knows how to render. */
enum class MiotControlKind(val key: String) {
    POWER("power"),
    MODE("mode"),
    FAN_LEVEL("fan_level"),
    BRIGHTNESS("brightness"),
    TARGET_TEMPERATURE("target_temperature"),
    COLOR_TEMPERATURE("color_temperature"),
    TEMPERATURE("temperature"),
    HUMIDITY("humidity"),
    PM25("pm25"),
    AIR_QUALITY("air_quality"),
    FILTER_LIFE("filter_life"),
    BATTERY("battery"),
    ACTION("action"),
    ;

    val isSensor: Boolean
        get() = this in setOf(TEMPERATURE, HUMIDITY, PM25, AIR_QUALITY, FILTER_LIFE, BATTERY)
}

data class MiotOption(
    val value: Long,
    /** Neutral Spanish label the UI shows. */
    val label: String,
    /** Text from the spec, kept so commands can also match the device's word. */
    val raw: String = label,
)

data class MiotRange(val min: Double, val max: Double, val step: Double) {
    fun contains(value: Double): Boolean = value >= min && value <= max

    fun sliderSteps(): Int {
        if (step <= 0.0) return 0
        val count = ((max - min) / step).toInt()
        return (count - 1).coerceAtLeast(0)
    }
}

/**
 * One semantic control. [piid] is set for properties, [aiid] for actions.
 * [options] comes from the spec `value-list`, [range] from `value-range`, and
 * [writable] from `access` containing `write`.
 */
data class MiotControl(
    val kind: MiotControlKind,
    val siid: Int,
    val piid: Int? = null,
    val aiid: Int? = null,
    val slug: String,
    val label: String,
    val writable: Boolean,
    val format: String = "",
    val unit: String? = null,
    val options: List<MiotOption> = emptyList(),
    val range: MiotRange? = null,
) {
    val isSensor: Boolean get() = kind.isSensor
    val isAction: Boolean get() = kind == MiotControlKind.ACTION

    /** Stable key for `devices do` / `devices get`. */
    val key: String get() = if (isAction) "action:$slug" else kind.key

    /** `siid.piid`, the key the values map uses. */
    val propertyKey: String get() = "$siid.${piid ?: 0}"
}

/** A property or action the mapper does not know; shown as optional extras. */
data class MiotExtra(
    val siid: Int,
    val piid: Int? = null,
    val aiid: Int? = null,
    val slug: String,
    val label: String,
    val format: String = "",
    val writable: Boolean = false,
    val unit: String? = null,
)

data class MiotDevice(
    val urn: String,
    val description: String,
    val deviceClass: MiotDeviceClass,
    val controls: List<MiotControl>,
    val extras: List<MiotExtra> = emptyList(),
) {
    fun control(kind: MiotControlKind): MiotControl? = controls.firstOrNull { it.kind == kind }

    fun action(slug: String): MiotControl? =
        controls.firstOrNull { it.isAction && it.slug == slug }

    fun controlByKey(key: String): MiotControl? {
        val clean = key.trim().lowercase(Locale.ROOT)
        if (clean.startsWith("action:")) return action(clean.removePrefix("action:"))
        return controls.firstOrNull { it.key == clean }
    }

    val sensors: List<MiotControl> get() = controls.filter { it.isSensor }
    val actions: List<MiotControl> get() = controls.filter { it.isAction }
    val writableControls: List<MiotControl> get() = controls.filter { it.writable && !it.isSensor }
}

/**
 * Maps a MiOT spec document to semantic controls (research §3): by URN slug,
 * never by description text, so the same purifier in any language works.
 *
 * Standard `urn:miot-spec-v2:*` properties become controls; vendor namespaces
 * (`urn:zhimi-spec:*`, `urn:yeelink-spec:*`) and unknown slugs become the
 * optional [MiotDevice.extras] list and are never rendered as controls.
 */
object MiotMapper {

    fun map(doc: MiotInstanceDoc): MiotDevice {
        val deviceClass = MiotDeviceClass.fromSlug(doc.type.split(':').getOrNull(3))
        val controls = mutableListOf<MiotControl>()
        val extras = mutableListOf<MiotExtra>()
        val seen = mutableSetOf<MiotControlKind>()

        for (service in doc.services) {
            for (property in service.properties) {
                val slug = slugOf(property.type)
                val kind = PRODUCT_PROPERTIES[slug]
                if (kind == null || !isStandard(property.type) || kind in seen) {
                    extras += MiotExtra(
                        siid = service.iid,
                        piid = property.iid,
                        slug = slug,
                        label = labelFor(slug, property.description),
                        format = property.format,
                        writable = property.access.contains(ACCESS_WRITE),
                        unit = unitValue(property),
                    )
                    continue
                }
                seen += kind
                controls += MiotControl(
                    kind = kind,
                    siid = service.iid,
                    piid = property.iid,
                    slug = slug,
                    label = labelFor(slug, property.description),
                    writable = property.access.contains(ACCESS_WRITE),
                    format = property.format,
                    unit = unitValue(property),
                    options = property.valueList.map { option ->
                        MiotOption(
                            value = option.value,
                            label = MiotLabels.optionLabel(option.description),
                            raw = option.description,
                        )
                    },
                    range = rangeOf(property),
                )
            }
            for (action in service.actions) {
                val slug = slugOf(action.type)
                if (isStandard(action.type) && slug in PRODUCT_ACTIONS) {
                    controls += MiotControl(
                        kind = MiotControlKind.ACTION,
                        siid = service.iid,
                        aiid = action.iid,
                        slug = slug,
                        label = labelFor(slug, action.description),
                        writable = true,
                    )
                } else {
                    extras += MiotExtra(
                        siid = service.iid,
                        aiid = action.iid,
                        slug = slug,
                        label = labelFor(slug, action.description),
                    )
                }
            }
        }

        val ordered = controls.sortedWith(
            compareBy<MiotControl> { order(it) }.thenBy { it.siid }.thenBy { it.piid ?: 0 },
        )
        return MiotDevice(
            urn = doc.type,
            description = doc.description,
            deviceClass = deviceClass,
            controls = ordered,
            extras = extras,
        )
    }

    /** Last URN segment before the vendor: `...:property:on:00000006:...` -> `on`. */
    fun slugOf(type: String): String = type.split(':').getOrNull(3).orEmpty()

    fun isStandard(type: String): Boolean = type.startsWith(STANDARD_NAMESPACE)

    private fun rangeOf(property: MiotPropertyDoc): MiotRange? {
        val range = property.valueRange
        if (range.size < 2) return null
        val step = range.getOrNull(2)?.takeIf { it > 0.0 } ?: 1.0
        return MiotRange(min = range[0], max = range[1], step = step)
    }

    private fun unitValue(property: MiotPropertyDoc): String? =
        property.unit?.takeIf { it.isNotBlank() && it != "none" && it != "null" }

    private fun order(control: MiotControl): Int = when (control.kind) {
        MiotControlKind.POWER -> 0
        MiotControlKind.MODE -> 1
        MiotControlKind.FAN_LEVEL -> 2
        MiotControlKind.BRIGHTNESS -> 3
        MiotControlKind.TARGET_TEMPERATURE -> 4
        MiotControlKind.COLOR_TEMPERATURE -> 5
        MiotControlKind.TEMPERATURE -> 10
        MiotControlKind.HUMIDITY -> 11
        MiotControlKind.PM25 -> 12
        MiotControlKind.AIR_QUALITY -> 13
        MiotControlKind.FILTER_LIFE -> 14
        MiotControlKind.BATTERY -> 15
        MiotControlKind.ACTION -> 20
    }

    private fun labelFor(slug: String, fallback: String): String =
        MiotLabels.controlLabel(slug) ?: MiotLabels.prettify(fallback.ifBlank { slug })

    private const val STANDARD_NAMESPACE = "urn:miot-spec-v2:"
    private const val ACCESS_WRITE = "write"

    private val PRODUCT_PROPERTIES: Map<String, MiotControlKind> = mapOf(
        "on" to MiotControlKind.POWER,
        "mode" to MiotControlKind.MODE,
        "fan-level" to MiotControlKind.FAN_LEVEL,
        "brightness" to MiotControlKind.BRIGHTNESS,
        "target-temperature" to MiotControlKind.TARGET_TEMPERATURE,
        "color-temperature" to MiotControlKind.COLOR_TEMPERATURE,
        "temperature" to MiotControlKind.TEMPERATURE,
        "relative-humidity" to MiotControlKind.HUMIDITY,
        "pm2.5-density" to MiotControlKind.PM25,
        "air-quality" to MiotControlKind.AIR_QUALITY,
        "filter-life-level" to MiotControlKind.FILTER_LIFE,
        "battery-level" to MiotControlKind.BATTERY,
    )

    private val PRODUCT_ACTIONS: Set<String> = setOf(
        "reset-filter-life",
        "toggle",
    )
}

/** Neutral Spanish copy for the mapper; technical keys stay English. */
object MiotLabels {

    fun controlLabel(slug: String): String? = when (slug) {
        "on" -> "Encendido"
        "mode" -> "Modo"
        "fan-level" -> "Nivel de ventilación"
        "brightness" -> "Brillo"
        "target-temperature" -> "Temperatura objetivo"
        "color-temperature" -> "Temperatura de color"
        "temperature" -> "Temperatura"
        "relative-humidity" -> "Humedad"
        "pm2.5-density" -> "PM 2.5"
        "air-quality" -> "Calidad del aire"
        "filter-life-level" -> "Vida del filtro"
        "battery-level" -> "Batería"
        "reset-filter-life" -> "Reiniciar vida del filtro"
        "toggle" -> "Alternar"
        else -> null
    }

    fun optionLabel(raw: String): String {
        val clean = raw.trim()
        if (clean.isEmpty()) return clean
        OPTION_LABELS[clean.lowercase(Locale.ROOT)]?.let { return it }
        return when {
            LEVEL.matches(clean) -> "Nivel " + LEVEL.matchEntire(clean)?.groupValues?.get(1)
            else -> prettify(clean)
        }
    }

    fun prettify(raw: String): String {
        val text = raw.replace('-', ' ').replace('_', ' ').trim()
        if (text.isEmpty()) return raw
        return text.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    private val LEVEL = Regex("^level\\s*([0-9]{1,2})$", RegexOption.IGNORE_CASE)

    private val OPTION_LABELS = mapOf(
        "auto" to "Automático",
        "automatic" to "Automático",
        "sleep" to "Dormir",
        "favorite" to "Favorito",
        "favourite" to "Favorito",
        "manual" to "Manual",
        "low" to "Bajo",
        "medium" to "Medio",
        "high" to "Alto",
        "silent" to "Silencioso",
        "strong" to "Potente",
        "cool" to "Frío",
        "heat" to "Calor",
        "dry" to "Seco",
        "fan" to "Ventilación",
        "idle" to "En espera",
        "off" to "Apagado",
        "close" to "Apagado",
        "bright" to "Brillante",
        "brightest" to "Máximo",
        "reading" to "Lectura",
        "computer" to "Computadora",
        "night reading" to "Lectura nocturna",
    )
}

/** Parsing and rendering of raw MiOT values. */
object MiotValues {

    /** Maps an off/on, a value-list number or label, or a range number. */
    fun parse(control: MiotControl, raw: String): JsonElement? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        if (control.format == "bool") {
            return when (normalize(text)) {
                "on", "true", "1", "si", "encendido", "encender", "prendido" -> JsonPrimitive(true)
                "off", "false", "0", "no", "apagado", "apagar" -> JsonPrimitive(false)
                else -> null
            }
        }
        val number = text.toDoubleOrNull()
        if (control.options.isNotEmpty()) {
            val byNumber = number?.let { candidate ->
                control.options.firstOrNull { it.value.toDouble() == candidate }
            }
            val target = normalize(text)
            val byLabel = control.options.firstOrNull {
                normalize(it.label) == target ||
                    normalize(it.raw) == target ||
                    normalize(MiotLabels.prettify(it.raw)) == target
            }
            val option = byNumber ?: byLabel ?: return null
            return JsonPrimitive(option.value)
        }
        val range = control.range
        if (range != null) {
            if (number == null || !range.contains(number)) return null
            return numberPrimitive(number)
        }
        val parsed = number ?: return null
        return numberPrimitive(parsed)
    }

    /** A range value aligned to the spec step, for sliders. */
    fun forRange(control: MiotControl, value: Double): JsonElement? {
        val range = control.range ?: return null
        if (!range.contains(value)) return null
        val steps = Math.round((value - range.min) / range.step).toDouble()
        return numberPrimitive(range.min + steps * range.step)
    }

    /** Sensor text: the value as reported plus its unit (`21.4 °C`). */
    fun display(control: MiotControl, value: JsonElement?): String? {
        if (value !is JsonPrimitive) return null
        if (control.kind == MiotControlKind.POWER) {
            return if (value.booleanOrNull == true) "Encendido" else "Apagado"
        }
        if (control.options.isNotEmpty()) {
            val number = value.doubleOrNull ?: value.content.toDoubleOrNull()
            val option = control.options.firstOrNull { it.value.toDouble() == number }
            if (option != null) return option.label
        }
        val text = when {
            value.booleanOrNull != null -> if (value.booleanOrNull == true) "Sí" else "No"
            value.doubleOrNull != null -> formatNumber(requireNotNull(value.doubleOrNull))
            else -> value.content
        }
        val unit = unitLabel(control.unit)
        return if (unit == null) text else "$text $unit"
    }

    /** Unit from the property, or `°C` for a target temperature without one. */
    fun unitValue(control: MiotControl): String? =
        unitLabel(control.unit) ?: if (control.kind == MiotControlKind.TARGET_TEMPERATURE) "°C" else null

    fun unitLabel(unit: String?): String? = when (unit?.trim()) {
        null, "", "none", "null", "undefined" -> null
        "percentage" -> "%"
        "celsius" -> "°C"
        "fahrenheit" -> "°F"
        "kelvin" -> "K"
        "μg/m3", "ug/m3" -> "µg/m³"
        "mg/m3" -> "mg/m³"
        "ppm" -> "ppm"
        "hours" -> "h"
        "days" -> "d"
        "minutes" -> "min"
        "seconds" -> "s"
        "arcdegrees" -> "°"
        "litre", "liter" -> "L"
        else -> unit.trim()
    }

    fun formatNumber(value: Double): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        val rounded = Math.round(value * 10.0) / 10.0
        return if (rounded == Math.floor(rounded) && !rounded.toString().contains('E')) {
            rounded.toLong().toString()
        } else {
            String.format(Locale.US, "%.1f", rounded)
        }
    }

    private fun numberPrimitive(value: Double): JsonPrimitive =
        if (value == Math.floor(value) && Math.abs(value) < 1e15) {
            JsonPrimitive(value.toLong())
        } else {
            JsonPrimitive(value)
        }

    private fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING, "")
            .trim()

    private val COMBINING = Regex("\\p{Mn}+")
}
