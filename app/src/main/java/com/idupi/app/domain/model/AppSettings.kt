package com.idupi.app.domain.model

import kotlinx.serialization.Serializable

/**
 * Shared app settings (desk-phone parity P3): the server keeps one source of
 * truth for the theme and the agent choices, and the phone mirrors it.
 *
 * ARGB colours travel as unsigned 32-bit integers on the wire. Kotlin's [Int]
 * cannot hold `0xFF6366F1` as a positive number, so the wire model keeps them
 * in [Long] and [toThemeColors] narrows them back to the [Int] the palette uses.
 */
@Serializable
data class AppSettings(
    val revision: Int = 0,
    val catalogRevision: Int? = null,
    val theme: AppTheme = AppTheme(),
    val agent: AppAgentSettings = AppAgentSettings(),
    val options: AppSettingsOptions = AppSettingsOptions(),
) {
    /** Agent id for project terminals, or null when the server sent none. */
    fun terminalAgentIdOrNull(): String? =
        agent.terminalAgentId.takeIf { it.isNotBlank() }

    /** Label of the configured terminal agent, falling back to its id. */
    fun terminalAgentLabel(): String =
        options.terminalAgents.firstOrNull { it.id == agent.terminalAgentId }?.label
            ?: agent.terminalAgentId

    /** Compact "<model> · <effort> · <terminal>" used by the bubble panel. */
    fun compactAgentLabel(): String =
        listOf(agent.model, agent.effort, terminalAgentLabel())
            .filter { it.isNotBlank() }
            .joinToString(" · ")
}

@Serializable
data class AppTheme(
    val mode: String = "DARK",
    val preset: String = "INDIGO",
    val custom: AppThemeColors = AppThemeColors(),
)

@Serializable
data class AppThemeColors(
    val accentArgb: Long = 0xFF6366F1L,
    val backgroundArgb: Long = 0xFF0B0F19L,
    val cardArgb: Long = 0xFF161E2EL,
    val textArgb: Long = 0xFFF8FAFCL,
)

@Serializable
data class AppAgentSettings(
    val agent: String = "claude",
    val provider: String = "anthropic",
    val model: String = "claude-sonnet-5-5",
    val effort: String = "medium",
    val terminalAgentId: String = "claude",
    val bindings: Map<String, AppAgentBinding> = emptyMap(),
)

@Serializable
data class AppAgentBinding(
    val provider: String = "",
    val model: String = "",
    val effort: String = "",
)

@Serializable
data class AppSettingsOptions(
    val agents: List<AppAgentOption> = emptyList(),
    val terminalAgents: List<AppTerminalAgentOption> = emptyList(),
    val providers: Map<String, List<String>> = emptyMap(),
    val models: Map<String, List<String>> = emptyMap(),
    val agentCatalogs: Map<String, AppAgentCatalog> = emptyMap(),
    val efforts: List<String> = emptyList(),
    val modes: List<String> = emptyList(),
    val presets: List<String> = emptyList(),
)

@Serializable
data class AppAgentOption(
    val id: String,
    val label: String,
    val turnSupported: Boolean = false,
    val turnSupportedBySurface: AppTurnSupport? = null,
)

@Serializable
data class AppTerminalAgentOption(
    val id: String,
    val label: String,
    val available: Boolean = false,
)

/**
 * Partial PUT body (`PUT /api/v1/app-settings`). Null members are omitted, so
 * only the sections the owner touched travel; [baseRevision] is stamped by the
 * sync layer right before the call.
 */
@Serializable
data class AppSettingsPartial(
    val theme: AppThemePartial? = null,
    val agent: AppAgentPartial? = null,
    val baseRevision: Int? = null,
)

@Serializable
data class AppThemePartial(
    val mode: String? = null,
    val preset: String? = null,
    val custom: AppThemeColors? = null,
)

@Serializable
data class AppAgentPartial(
    val agent: String? = null,
    val provider: String? = null,
    val model: String? = null,
    val effort: String? = null,
    val terminalAgentId: String? = null,
    val bindings: Map<String, AppAgentBindingPartial>? = null,
)

@Serializable
data class AppAgentBindingPartial(
    val provider: String? = null,
    val model: String? = null,
    val effort: String? = null,
)

// --- wire <-> phone mappings -------------------------------------------------

fun AppTheme.toThemeSettings(): ThemeSettings = ThemeSettings(
    mode = ThemeMode.entries.firstOrNull { it.name == mode } ?: ThemeMode.DARK,
    preset = ThemePreset.entries.firstOrNull { it.name == preset } ?: ThemePreset.INDIGO,
    custom = custom.toThemeColors(),
)

fun ThemeSettings.toAppTheme(): AppTheme = AppTheme(
    mode = mode.name,
    preset = preset.name,
    custom = custom.toAppThemeColors(),
)

fun AppThemeColors.toThemeColors(): ThemeColors = ThemeColors(
    accentArgb = accentArgb.toInt(),
    backgroundArgb = backgroundArgb.toInt(),
    cardArgb = cardArgb.toInt(),
    textArgb = textArgb.toInt(),
)

fun ThemeColors.toAppThemeColors(): AppThemeColors = AppThemeColors(
    accentArgb = accentArgb.toLong() and UNSIGNED_INT_MASK,
    backgroundArgb = backgroundArgb.toLong() and UNSIGNED_INT_MASK,
    cardArgb = cardArgb.toLong() and UNSIGNED_INT_MASK,
    textArgb = textArgb.toLong() and UNSIGNED_INT_MASK,
)

/** Overlays the non-null patch fields on this theme (server merge semantics). */
fun AppTheme.mergedWith(patch: AppThemePartial?): AppTheme {
    if (patch == null) return this
    return copy(
        mode = patch.mode ?: mode,
        preset = patch.preset ?: preset,
        custom = patch.custom ?: custom,
    )
}

/** Overlays the non-null patch fields on this agent (server merge semantics). */
fun AppAgentSettings.mergedWith(patch: AppAgentPartial?): AppAgentSettings {
    if (patch == null) return this
    return copy(
        agent = patch.agent ?: agent,
        provider = patch.provider ?: provider,
        model = patch.model ?: model,
        effort = patch.effort ?: effort,
        terminalAgentId = patch.terminalAgentId ?: terminalAgentId,
        bindings = bindings.mergedWith(patch.bindings),
    )
}

/** Merges one agent's fields without dropping bindings owned by other agents. */
private fun Map<String, AppAgentBinding>.mergedWith(
    patch: Map<String, AppAgentBindingPartial>?,
): Map<String, AppAgentBinding> {
    if (patch == null) return this
    val merged = toMutableMap()
    patch.forEach { (agentId, binding) ->
        val current = merged[agentId] ?: AppAgentBinding()
        merged[agentId] = current.copy(
            provider = binding.provider ?: current.provider,
            model = binding.model ?: current.model,
            effort = binding.effort ?: current.effort,
        )
    }
    return merged
}

private const val UNSIGNED_INT_MASK: Long = 0xFFFFFFFFL
