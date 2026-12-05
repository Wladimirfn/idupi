package com.idupi.app.data.vehicle

import java.net.URI
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** What kind of research turn a prompt is for. */
enum class VehicleResearchKind {
    /** Used-market range plus manufacturer maintenance schedule. */
    MARKET_VALUE_AND_PLAN,

    /** Structured extraction from a pasted plate report. */
    REPORT_EXTRACT,
}

/** Content-free outcome of one vehicle research turn, safe to log. */
enum class VehicleResearchOutcome(val token: String) {
    OK("ok"),
    UNREACHABLE("unreachable"),
    TIMEOUT("timeout"),
    INVALID("invalid"),
}

/**
 * One research turn: the outcome plus the agent's raw text. The text is
 * parsed by the caller and is never logged.
 */
data class VehicleResearchTurn(
    val outcome: VehicleResearchOutcome,
    val text: String? = null,
)

/** A referential market range and/or maintenance plan found by the agent. */
data class VehicleResearchResult(
    val marketValue: VehicleMarketValue? = null,
    val maintenancePlan: VehicleMaintenancePlan? = null,
)

/**
 * Values the agent extracted from a pasted plate report. Owner personal data
 * is explicitly out of scope and never parsed.
 */
data class VehicleReportExtraction(
    val tasacionFiscalClp: Long? = null,
    val permisoClp: Long? = null,
    val year: Int? = null,
    val odometerKm: Int? = null,
    val revisionTecnica: String = "",
    val spec: Map<VehicleSpecKey, String> = emptyMap(),
) {
    val isEmpty: Boolean
        get() = tasacionFiscalClp == null &&
            permisoClp == null &&
            year == null &&
            odometerKm == null &&
            revisionTecnica.isBlank() &&
            spec.isEmpty()
}

/**
 * R10f: pure prompts and tolerant parsers for the online vehicle data turn.
 *
 * The agent runs on the owner's PC because only it can browse; the phone
 * never scrapes a site and never solves the SII captcha. Prompts carry the
 * car's identity and spec facts but never the plate. Parsers follow
 * IduCarIntentRouter's rule: tolerate packaging (prose, code fences), then be
 * strict about meaning, caps and source schemes.
 */
object VehicleResearchPolicy {

    /** The owner is asking the agent to browse; allow a real search. */
    const val BUDGET_MS = 120_000L

    /** A pasted report is capped so it cannot blow the prompt budget. */
    const val MAX_REPORT_CHARS = 12_000

    const val MAX_PLAN_ITEMS = 20
    const val MAX_SOURCES = 8
    const val MAX_NOTES_CHARS = 400
    const val MAX_ITEM_CHARS = 200
    const val MAX_SOURCE_CHARS = 500
    const val MAX_REVISION_CHARS = 300
    const val MAX_SPEC_VALUE_CHARS = 48

    private const val MIN_YEAR = 1900
    private const val MAX_YEAR = 2100
    private const val MAX_ODOMETER_KM = 2_000_000L

    /**
     * Builds the neutral-Spanish prompt for [kind]. For
     * [VehicleResearchKind.REPORT_EXTRACT] this carries the extraction rules
     * only; [buildReportPrompt] appends the pasted report.
     */
    fun buildPrompt(
        vehicle: VehicleProfile,
        spec: VehicleSpecSheet?,
        kind: VehicleResearchKind,
    ): String = when (kind) {
        VehicleResearchKind.MARKET_VALUE_AND_PLAN -> marketPrompt(vehicle, spec)
        VehicleResearchKind.REPORT_EXTRACT -> reportInstructions()
    }

    private fun marketPrompt(vehicle: VehicleProfile, spec: VehicleSpecSheet?): String =
        buildString {
            appendLine("Eres un investigador de datos para el mercado automotriz chileno.")
            appendLine("Busca en la web, con fuentes actuales, dos cosas para este auto:")
            appendLine(
                "- El rango de precio de mercado usado en Chile, en pesos chilenos. " +
                    "Revisa anuncios en Chileautos, Yapo y Mercado Libre, entre otros.",
            )
            appendLine(
                "- La pauta de mantención del fabricante para este modelo en Chile, " +
                    "con el kilometraje o los meses de cada servicio.",
            )
            appendLine()
            appendLine("Auto:")
            appendLine("- Marca: ${vehicle.brand.trim().ifBlank { "sin dato" }}")
            appendLine("- Modelo: ${modelName(vehicle)}")
            vehicle.year?.let { appendLine("- Año: $it") }
            spec?.versionLabel
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { appendLine("- Versión: ${it.take(80)}") }
            specFacts(spec).forEach { (label, value) -> appendLine("- $label: $value") }
            appendLine()
            appendLine("Responde solo con un objeto JSON válido, sin explicación ni bloques de código:")
            appendLine(
                """{"marketValue":{"minClp":null,"maxClp":null,"notes":"..."},""" +
                    """"maintenancePlan":[{"km":10000,"months":12,"items":"..."}],""" +
                    """"sources":["https://..."]}""",
            )
            appendLine()
            appendLine("Reglas:")
            appendLine("- Precios en pesos chilenos enteros, sin puntos ni símbolos; usa null si falta un dato.")
            appendLine("- maintenancePlan: una fila por servicio; km y months pueden ser null; items es breve.")
            appendLine("- sources: solo URLs http(s) de donde salieron los datos, máximo $MAX_SOURCES.")
            appendLine("- No incluyas la patente ni datos personales del dueño.")
            appendLine(
                """- Si no encuentras datos confiables, responde {"marketValue":null,"maintenancePlan":[],"sources":[]}.""",
            )
        }

    private fun modelName(vehicle: VehicleProfile): String {
        val makeModel = listOf(vehicle.brand, vehicle.model)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" ")
        return makeModel.ifBlank { vehicle.name.trim().ifBlank { "sin dato" } }
    }

    private fun specFacts(spec: VehicleSpecSheet?): List<Pair<String, String>> = buildList {
        if (spec == null) return@buildList
        val engine = listOf(
            spec.value(VehicleSpecKey.ENGINE_TYPE),
            spec.value(VehicleSpecKey.DISPLACEMENT),
        ).filter { it.isNotEmpty() }.joinToString(" ")
        if (engine.isNotEmpty()) add("Motor" to engine)
        spec.value(VehicleSpecKey.TRANSMISSION_TYPE)
            .takeIf { it.isNotEmpty() }?.let { add("Transmisión" to it) }
        spec.value(VehicleSpecKey.TIRES)
            .takeIf { it.isNotEmpty() }?.let { add("Neumáticos" to it) }
    }

    /** The report extraction prompt with the pasted text capped and appended. */
    fun buildReportPrompt(reportText: String): String = buildString {
        appendLine(reportInstructions())
        appendLine()
        appendLine("Informe pegado por el dueño:")
        append(reportText.trim().take(MAX_REPORT_CHARS))
    }

    private fun reportInstructions(): String = buildString {
        appendLine("Eres un extractor de datos de informes automotrices chilenos.")
        appendLine("Desde el texto de un informe por patente, extrae solo estos datos:")
        appendLine("- Tasación fiscal, permiso de circulación y año del vehículo, si aparecen.")
        appendLine("- Kilometraje u odómetro, si aparece.")
        appendLine("- Revisión técnica, si aparece.")
        appendLine(
            "- Datos de ficha técnica, solo con estas claves: " +
                VehicleSpecKey.entries.joinToString(", ") { it.name },
        )
        appendLine(
            "Ignora por completo los datos personales del dueño (nombres, RUT, direcciones, " +
                "teléfonos, correos) y no los repitas.",
        )
        appendLine("Responde solo con un objeto JSON válido, sin explicación ni bloques de código:")
        appendLine(
            """{"tasacionFiscalClp":null,"permisoClp":null,"year":null,""" +
                """"odometerKm":null,"revisionTecnica":null,"spec":{}}""",
        )
        appendLine(
            "Reglas: montos en pesos chilenos enteros; usa null cuando el dato no aparezca; " +
                "en spec usa el nombre exacto de la clave y el valor tal como aparece.",
        )
    }

    /**
     * Parses the market/plan reply. Returns null when nothing reliable was
     * found. Both blocks share the same filtered http(s) sources, the plan is
     * capped at [MAX_PLAN_ITEMS] rows and both use [asOfIso] as their date.
     */
    fun parse(
        raw: String?,
        asOfIso: String = LocalDate.now().toString(),
    ): VehicleResearchResult? {
        val root = parseRoot(raw ?: return null) ?: return null
        val sources = parseSources(root)
        val market = parseMarket(root, sources, asOfIso)
        val plan = parsePlan(root, sources, asOfIso)
        return if (market == null && plan == null) {
            null
        } else {
            VehicleResearchResult(marketValue = market, maintenancePlan = plan)
        }
    }

    /** Parses the report reply; null when it holds no usable value. */
    fun parseReport(raw: String?): VehicleReportExtraction? {
        val root = parseRoot(raw ?: return null) ?: return null
        val extraction = VehicleReportExtraction(
            tasacionFiscalClp = root.money("tasacionFiscalClp"),
            permisoClp = root.money("permisoClp"),
            year = root.number("year")
                ?.takeIf { it in MIN_YEAR..MAX_YEAR }
                ?.toInt(),
            odometerKm = root.number("odometerKm")
                ?.takeIf { it in 0..MAX_ODOMETER_KM }
                ?.toInt(),
            revisionTecnica = root.text("revisionTecnica", MAX_REVISION_CHARS).orEmpty(),
            spec = parseSpec(root),
        )
        return extraction.takeUnless { it.isEmpty }
    }

    private fun parseMarket(
        root: JsonObject,
        sources: List<String>,
        asOfIso: String,
    ): VehicleMarketValue? {
        val obj = root.element("marketValue") as? JsonObject ?: return null
        val min = obj.money("minClp")
        val max = obj.money("maxClp")
        val notes = obj.text("notes", MAX_NOTES_CHARS).orEmpty()
        if (min == null && max == null && notes.isEmpty()) return null
        val low = if (min != null && max != null) minOf(min, max) else min
        val high = if (min != null && max != null) maxOf(min, max) else max
        return VehicleMarketValue(
            minClp = low,
            maxClp = high,
            notes = notes,
            asOfIso = asOfIso.trim(),
            sources = sources,
            origin = VehicleDataOrigin.AGENT,
        )
    }

    private fun parsePlan(
        root: JsonObject,
        sources: List<String>,
        asOfIso: String,
    ): VehicleMaintenancePlan? {
        val array = root.element("maintenancePlan") as? JsonArray ?: return null
        val items = array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val km = obj.number("km")?.takeIf { it in 1..MAX_ODOMETER_KM }?.toInt()
            val months = obj.number("months")?.takeIf { it in 1..600 }?.toInt()
            val text = obj.text("items", MAX_ITEM_CHARS).orEmpty()
            if (km == null && months == null && text.isEmpty()) {
                null
            } else {
                VehicleMaintenancePlanItem(km = km, months = months, items = text)
            }
        }.take(MAX_PLAN_ITEMS)
        if (items.isEmpty()) return null
        return VehicleMaintenancePlan(
            items = items,
            notes = "",
            sources = sources,
            asOfIso = asOfIso.trim(),
            origin = VehicleDataOrigin.AGENT,
        )
    }

    private fun parseSources(root: JsonObject): List<String> {
        val array = root.element("sources") as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val url = (element as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.contentOrNull
                ?.trim()
                ?.take(MAX_SOURCE_CHARS)
                ?: return@mapNotNull null
            url.takeIf { isHttpUrl(it) }
        }.distinct().take(MAX_SOURCES)
    }

    private fun parseSpec(root: JsonObject): Map<VehicleSpecKey, String> {
        val obj = root.element("spec") as? JsonObject ?: return emptyMap()
        return obj.entries.mapNotNull { (name, element) ->
            val key = VehicleSpecKey.entries
                .firstOrNull { it.name.equals(name.trim(), ignoreCase = true) }
                ?: return@mapNotNull null
            val value = (element as? JsonPrimitive)
                ?.contentOrNull
                ?.trim()
                ?.take(MAX_SPEC_VALUE_CHARS)
                ?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            key to value
        }.toMap()
    }

    private fun parseRoot(raw: String): JsonObject? {
        val candidate = extractJsonObject(raw) ?: return null
        return runCatching { Json.parseToJsonElement(candidate).jsonObject }.getOrNull()
    }

    /** True only for a well-formed absolute http(s) URL with a host. */
    private fun isHttpUrl(raw: String): Boolean = try {
        val uri = URI(raw)
        val scheme = uri.scheme?.lowercase()
        (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    } catch (_: Exception) {
        false
    }

    /** First balanced JSON object, ignoring braces inside string literals. */
    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (index in start until raw.length) {
            val char = raw[index]
            if (inString) {
                when {
                    escaped -> escaped = false
                    char == '\\' -> escaped = true
                    char == '"' -> inString = false
                }
                continue
            }
            when (char) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return raw.substring(start, index + 1)
                }
            }
        }
        return null
    }

    private fun JsonObject.element(key: String): JsonElement? =
        this[key] ?: entries.firstOrNull { it.key.equals(key, ignoreCase = true) }?.value

    private fun JsonObject.text(key: String, maxChars: Int): String? =
        (element(key) as? JsonPrimitive)
            ?.contentOrNull
            ?.trim()
            ?.take(maxChars)
            ?.takeIf { it.isNotEmpty() }

    private fun JsonObject.number(key: String): Long? {
        val content = (element(key) as? JsonPrimitive)
            ?.contentOrNull
            ?.trim()
            ?: return null
        return content.toLongOrNull()
            ?: content
                .filter { it.isDigit() }
                .takeIf { it.isNotEmpty() }
                ?.toLongOrNull()
    }

    /** A non-negative CLP amount; zero is treated as missing. */
    private fun JsonObject.money(key: String): Long? =
        number(key)?.takeIf { it > 0L }
}
