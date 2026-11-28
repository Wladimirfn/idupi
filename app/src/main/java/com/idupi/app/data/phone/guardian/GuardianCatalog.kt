package com.idupi.app.data.phone.guardian

import android.content.Context
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One OEM-profile suggestion shown as "Sugeridas" in Ajustes. */
data class GuardianSuggestion(
    val packageName: String,
    val label: String,
    val reason: String,
    val level: GuardianLevel,
    val oem: String,
)

/**
 * Parses `assets/guardian/oem-catalog.json` and picks the OEM profile
 * (phone-guardian T2).
 *
 * The asset shape is binding:
 * `{ "samsung": [...], "motorola": [...], "xiaomi": [...], "honor": [...],
 *    "common": [...] }`, each entry `{ "package", "label", "reason", "level" }`.
 * Only installed packages that are not already watched are suggested, and only
 * restrict levels (never `none`).
 */
object GuardianCatalog {

    const val COMMON = "common"
    const val ASSET = "guardian/oem-catalog.json"

    private val OEM_KEYS = listOf("samsung", "motorola", "xiaomi", "honor")

    @Serializable
    private data class CatalogEntryDto(
        @SerialName("package") val packageName: String = "",
        val label: String = "",
        val reason: String = "",
        val level: String = "",
    )

    @Serializable
    private data class CatalogFileDto(
        val samsung: List<CatalogEntryDto> = emptyList(),
        val motorola: List<CatalogEntryDto> = emptyList(),
        val xiaomi: List<CatalogEntryDto> = emptyList(),
        val honor: List<CatalogEntryDto> = emptyList(),
        val common: List<CatalogEntryDto> = emptyList(),
    )

    fun parse(raw: String?): List<GuardianSuggestion> {
        if (raw.isNullOrBlank()) return emptyList()
        val file = runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString<CatalogFileDto>(raw)
        }.getOrNull() ?: return emptyList()
        val byOem = mapOf(
            "samsung" to file.samsung,
            "motorola" to file.motorola,
            "xiaomi" to file.xiaomi,
            "honor" to file.honor,
            COMMON to file.common,
        )
        return byOem.flatMap { (oem, entries) ->
            entries.mapNotNull { dto ->
                val level = GuardianLevel.fromWire(dto.level) ?: return@mapNotNull null
                if (level == GuardianLevel.NONE) return@mapNotNull null
                if (dto.packageName.isBlank()) return@mapNotNull null
                GuardianSuggestion(
                    packageName = dto.packageName.trim(),
                    label = dto.label.trim().ifEmpty { dto.packageName.trim() },
                    reason = dto.reason.trim(),
                    level = level,
                    oem = oem,
                )
            }
        }
    }

    fun load(context: Context): List<GuardianSuggestion> = parse(
        runCatching {
            context.assets.open(ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()
    )

    /** "Samsung" / "motorola" / "Xiaomi" / "HONOR" -> their asset key. */
    fun oemKey(manufacturer: String?): String? {
        val value = manufacturer.orEmpty().lowercase()
        if (value.isBlank()) return null
        return OEM_KEYS.firstOrNull { value.contains(it) }
    }

    fun suggestions(
        catalog: List<GuardianSuggestion>,
        manufacturer: String?,
        installed: Set<String>,
        watched: Set<String>,
    ): List<GuardianSuggestion> {
        val oem = oemKey(manufacturer)
        return catalog.asSequence()
            .filter { it.oem == COMMON || (oem != null && it.oem == oem) }
            .filter { it.packageName in installed && it.packageName !in watched }
            .distinctBy { it.packageName }
            .sortedBy { it.label }
            .toList()
    }
}
