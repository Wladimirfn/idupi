package com.idupi.app.data.lan.homeassistant

import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRegistry
import java.net.URI
import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Minimal Home Assistant entity state parsed from `GET /api/states`. */
data class HaEntity(
    val entityId: String,
    val state: String,
    val friendlyName: String,
) {
    val domain: String get() = entityId.substringBefore('.')
}

/** Instance metadata parsed from `GET /api/config`. */
data class HaConfig(
    val locationName: String? = null,
    val version: String? = null,
)

/** Outcome of resolving a natural-language or explicit Home Assistant command. */
sealed interface HaCommandPlan {
    data class ServiceCall(
        val domain: String,
        val service: String,
        val entityId: String,
        val displayLabel: String,
    ) : HaCommandPlan

    data class Ambiguous(val candidates: List<HaEntity>) : HaCommandPlan
    data class Invalid(val reason: String) : HaCommandPlan
    data object NotFound : HaCommandPlan
}

/**
 * Pure protocol helpers for Home Assistant's local REST API.
 *
 * Uses local HTTP (`:8123` or the mDNS-advertised port) with a Long-Lived
 * Access Token stored in [com.idupi.app.data.lan.LanSecretStore]. One hub
 * bridges Matter, Zigbee, Z-Wave, Thread, ESPHome, and local Wi-Fi devices into
 * IDUPI with zero cloud dependency.
 */
object HomeAssistantProtocol {

    const val DRIVER_ID = "home-assistant"
    const val DEFAULT_PORT = 8123
    const val MIN_TOKEN_LENGTH = 16
    const val MAX_TOKEN_LENGTH = 512

    private val json = Json { ignoreUnknownKeys = true }
    private val IDENTIFIER_REGEX = Regex("^[a-z0-9_]+$")
    private val ENTITY_ID_REGEX = Regex("^[a-z0-9_]+\\.[a-z0-9_]+$")
    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")

    /**
     * Domains safe for natural-language control. Locks and alarm panels are
     * intentionally excluded from fuzzy voice/text matching unless explicitly
     * targeted by `domain.service entity_id`.
     */
    val CONTROLLABLE_DOMAINS = setOf(
        "light",
        "switch",
        "scene",
        "script",
        "fan",
        "cover",
        "climate",
        "media_player",
        "input_boolean",
    )

    private val ON_WORDS = setOf(
        "encender",
        "enciende",
        "prende",
        "prender",
        "activar",
        "activa",
        "ejecutar",
        "ejecuta",
        "on",
        "abrir",
        "abre",
    )
    private val OFF_WORDS = setOf(
        "apagar",
        "apaga",
        "desactivar",
        "desactiva",
        "off",
        "cerrar",
        "cierra",
    )
    private val TOGGLE_WORDS = setOf("alternar", "alterna", "toggle", "cambiar", "cambia")
    private val STOP_WORDS = setOf(
        "la",
        "el",
        "los",
        "las",
        "de",
        "del",
        "en",
        "mi",
        "escena",
        "modo",
        "script",
    )

    fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        val services = device.services.map(LanRegistry::normalizeService)
        if (services.any { it.startsWith("_home-assistant") }) return true
        if (DEFAULT_PORT in device.ports && (
                device.txt.containsKey("internal_url") ||
                    device.txt.containsKey("base_url") ||
                    device.name.contains("home", ignoreCase = true)
                )
        ) {
            return true
        }
        return listOfNotNull(device.name, device.manufacturer, device.model).any {
            it.contains("home assistant", ignoreCase = true) ||
                it.contains("homeassistant", ignoreCase = true)
        }
    }

    fun portOf(device: LanDevice): Int {
        if (DEFAULT_PORT in device.ports) return DEFAULT_PORT
        device.ports.firstOrNull { it in 1..65535 }?.let { return it }
        val urlHint = device.txt["internal_url"] ?: device.txt["base_url"]
        val parsedPort = urlHint?.let { raw ->
            runCatching { URI(raw).port }.getOrNull()?.takeIf { it in 1..65535 }
        }
        return parsedPort ?: DEFAULT_PORT
    }

    /** Validates and trims a Long-Lived Access Token before putting it in HTTP headers. */
    fun sanitizeToken(raw: String?): String? {
        val trimmed = raw?.trim()?.removePrefix("Bearer ")?.trim() ?: return null
        if (trimmed.length !in MIN_TOKEN_LENGTH..MAX_TOKEN_LENGTH) return null
        if (trimmed.any { it.code < 0x21 || it.code > 0x7E }) return null
        return trimmed
    }

    fun baseUrl(ip: String, port: Int = DEFAULT_PORT): String = "http://$ip:$port"

    fun apiRootUrl(ip: String, port: Int = DEFAULT_PORT): String = "${baseUrl(ip, port)}/api/"

    fun configUrl(ip: String, port: Int = DEFAULT_PORT): String = "${baseUrl(ip, port)}/api/config"

    fun statesUrl(ip: String, port: Int = DEFAULT_PORT): String = "${baseUrl(ip, port)}/api/states"

    fun serviceUrl(
        ip: String,
        domain: String,
        service: String,
        port: Int = DEFAULT_PORT,
    ): String? {
        val cleanDomain = domain.trim().lowercase(Locale.ROOT)
        val cleanService = service.trim().lowercase(Locale.ROOT)
        if (!IDENTIFIER_REGEX.matches(cleanDomain) || !IDENTIFIER_REGEX.matches(cleanService)) {
            return null
        }
        return "${baseUrl(ip, port)}/api/services/$cleanDomain/$cleanService"
    }

    fun entityServicePayload(entityId: String): String = buildJsonObject {
        put("entity_id", entityId)
    }.toString()

    fun isApiRunningResponse(raw: String): Boolean {
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return false
        return !root["message"]?.jsonPrimitive?.content.isNullOrBlank()
    }

    fun parseConfig(raw: String): HaConfig? {
        if (raw.isBlank()) return null
        val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
            ?: return null
        val location = root["location_name"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        val version = root["version"]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() }
        if (location == null && version == null) return null
        return HaConfig(locationName = location, version = version)
    }

    fun parseStates(raw: String): List<HaEntity> {
        if (raw.isBlank()) return emptyList()
        val array = runCatching { json.parseToJsonElement(raw).jsonArray }.getOrNull()
            ?: return emptyList()
        return array.mapNotNull { element ->
            val obj = element as? JsonObject ?: return@mapNotNull null
            val entityId = obj["entity_id"]?.jsonPrimitive?.content?.trim()
                ?.takeIf { ENTITY_ID_REGEX.matches(it) } ?: return@mapNotNull null
            val state = obj["state"]?.jsonPrimitive?.content?.trim().orEmpty()
            val friendly = (obj["attributes"] as? JsonObject)
                ?.get("friendly_name")?.jsonPrimitive?.content?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: entityId.substringAfter('.').replace('_', ' ')
            HaEntity(entityId = entityId, state = state, friendlyName = friendly)
        }
    }

    /**
     * Resolves either an explicit service call (`"light.turn_on light.living"`)
     * or a natural-language query (`"apagar luz escritorio"`, `"escena cine"`,
     * `"light.living"`) against the live entity catalogue.
     */
    fun planCommand(query: String, states: List<HaEntity>): HaCommandPlan {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return HaCommandPlan.Invalid("Indica una escena, entidad o servicio de Home Assistant.")
        }

        // 1. Explicit `domain.service entity_id` syntax (e.g. `light.turn_on light.living`)
        val parts = trimmed.split(WHITESPACE)
        if (parts.size == 2 && parts[0].contains('.') && ENTITY_ID_REGEX.matches(parts[1].lowercase(Locale.ROOT))) {
            val domain = parts[0].substringBefore('.').lowercase(Locale.ROOT)
            val service = parts[0].substringAfter('.').lowercase(Locale.ROOT)
            val entityId = parts[1].lowercase(Locale.ROOT)
            if (IDENTIFIER_REGEX.matches(domain) && IDENTIFIER_REGEX.matches(service)) {
                val label = states.firstOrNull { it.entityId == entityId }?.friendlyName ?: entityId
                return HaCommandPlan.ServiceCall(domain, service, entityId, label)
            }
        }

        // 2. Direct entity_id match (`scene.cine`, `light.living`)
        val lowered = trimmed.lowercase(Locale.ROOT)
        if (ENTITY_ID_REGEX.matches(lowered)) {
            val entity = states.firstOrNull { it.entityId == lowered }
                ?: return HaCommandPlan.NotFound
            if (entity.domain !in CONTROLLABLE_DOMAINS) {
                return HaCommandPlan.Invalid(
                    "Por seguridad, «${entity.entityId}» requiere el servicio explícito."
                )
            }
            return planForEntity(entity, intent = null)
        }

        // 3. Natural Spanish/English query against controllable entities
        val rawTokens = normalize(trimmed).split(' ').filter { it.isNotEmpty() }
        if (rawTokens.isEmpty()) return HaCommandPlan.NotFound

        val first = rawTokens.first()
        val (intent, searchTokens) = when {
            first in ON_WORDS && rawTokens.size > 1 -> "turn_on" to rawTokens.drop(1)
            first in OFF_WORDS && rawTokens.size > 1 -> "turn_off" to rawTokens.drop(1)
            first in TOGGLE_WORDS && rawTokens.size > 1 -> "toggle" to rawTokens.drop(1)
            else -> null to rawTokens
        }
        val cleaned = searchTokens.filter { it !in STOP_WORDS }.ifEmpty { searchTokens }
        val pool = states.filter { it.domain in CONTROLLABLE_DOMAINS }
        if (pool.isEmpty()) return HaCommandPlan.NotFound

        val wantedPhrase = cleaned.joinToString(" ")
        val exact = pool.filter { entity ->
            normalize(entity.friendlyName) == wantedPhrase ||
                normalize(entity.entityId.substringAfter('.')) == wantedPhrase
        }
        if (exact.size == 1) return planForEntity(exact.first(), intent)
        if (exact.size > 1) return HaCommandPlan.Ambiguous(exact.take(5))

        val scored = pool.mapNotNull { entity ->
            val hayTokens = normalize(
                "${entity.friendlyName} ${entity.entityId.substringAfter('.')}"
            ).split(' ').filter { it.isNotEmpty() }.toSet()
            if (hayTokens.isEmpty()) return@mapNotNull null
            val allMatched = cleaned.all { token ->
                hayTokens.any { it == token || (token.length >= 3 && it.startsWith(token)) }
            }
            if (!allMatched) return@mapNotNull null
            val exactHits = cleaned.count { it in hayTokens }
            val extraTokens = (hayTokens.size - cleaned.size).coerceAtLeast(0)
            val score = exactHits * 10 - extraTokens
            entity to score
        }.sortedByDescending { it.second }

        if (scored.isEmpty()) return HaCommandPlan.NotFound
        val topScore = scored.first().second
        val topMatches = scored.filter { it.second == topScore }.map { it.first }
        if (topMatches.size > 1) return HaCommandPlan.Ambiguous(topMatches.take(5))
        return planForEntity(topMatches.first(), intent)
    }

    fun formatSummary(fallbackName: String, config: HaConfig?, states: List<HaEntity>): String {
        val title = config?.locationName ?: fallbackName
        val ver = config?.version?.let { " (v$it)" }.orEmpty()
        val controllable = states.filter { it.domain in CONTROLLABLE_DOMAINS }
        if (controllable.isEmpty()) {
            return "Home Assistant «$title»$ver conectado."
        }
        val counts = listOf(
            "luces" to controllable.count { it.domain == "light" },
            "interruptores" to controllable.count { it.domain == "switch" },
            "escenas" to controllable.count { it.domain == "scene" || it.domain == "script" },
            "clima/otros" to controllable.count {
                it.domain !in setOf("light", "switch", "scene", "script")
            },
        ).filter { it.second > 0 }.joinToString(", ") { "${it.second} ${it.first}" }
        val samples = controllable.take(5).joinToString(", ") { it.friendlyName }
        return "Home Assistant «$title»$ver · $counts. Ejemplos: $samples."
    }

    private fun planForEntity(entity: HaEntity, intent: String?): HaCommandPlan.ServiceCall {
        val service = when {
            entity.domain == "scene" || entity.domain == "script" -> "turn_on"
            entity.domain == "cover" && intent == "turn_on" -> "open_cover"
            entity.domain == "cover" && intent == "turn_off" -> "close_cover"
            intent != null -> intent
            else -> "toggle"
        }
        val serviceDomain = if (service == "toggle" && entity.domain == "cover") {
            "cover"
        } else {
            entity.domain
        }
        return HaCommandPlan.ServiceCall(
            domain = serviceDomain,
            service = service,
            entityId = entity.entityId,
            displayLabel = entity.friendlyName,
        )
    }

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()
}
