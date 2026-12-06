package com.idupi.app.domain.model

import java.util.Locale
import kotlinx.serialization.Serializable

/** The complete server-owned agent catalog. */
@Serializable
data class AppAgentCatalogResponse(
    val catalogRevision: Int? = null,
    val agents: List<AppAgentCatalog> = emptyList(),
)

/** Provider/model options for one terminal agent. */
@Serializable
data class AppAgentCatalog(
    val id: String,
    val label: String = "",
    val available: Boolean = true,
    val status: String = "ok",
    val stale: Boolean = false,
    val providers: List<AppCatalogProvider> = emptyList(),
    val models: List<AppCatalogModel> = emptyList(),
)

@Serializable
data class AppCatalogProvider(
    val id: String,
    val label: String = "",
    val keyActive: Boolean = false,
)

@Serializable
data class AppCatalogModel(
    val id: String,
    val provider: String,
    val label: String = "",
    val efforts: List<String> = emptyList(),
)

@Serializable
data class AppTurnSupport(
    val phone: Boolean = false,
    val desk: Boolean = false,
)

fun providersWithActiveKeys(catalog: AppAgentCatalog): List<AppCatalogProvider> =
    catalog.providers.filter { it.keyActive }

fun modelsForProvider(catalog: AppAgentCatalog, providerId: String): List<AppCatalogModel> {
    if (providersWithActiveKeys(catalog).none { it.id == providerId }) return emptyList()
    return catalog.models.filter { it.provider == providerId }
}

fun filterCatalogModels(models: List<AppCatalogModel>, query: String): List<AppCatalogModel> {
    val needle = query.trim().lowercase(Locale.ROOT)
    if (needle.isEmpty()) return models
    return models.filter { model ->
        listOf(model.id, model.label, model.provider).any {
            it.lowercase(Locale.ROOT).contains(needle)
        }
    }
}

/** A newly selected model uses the server's preferred effort order, like the desk. */
fun effortForModelChange(model: AppCatalogModel): String {
    val choices = model.efforts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    if (choices.isEmpty()) return ""
    if ("high" in choices) return "high"
    return choices[choices.size / 2].ifEmpty { choices.first() }
}

fun shouldRefetchCatalog(previousRevision: Int?, nextRevision: Int?): Boolean =
    previousRevision != null && nextRevision != null && nextRevision > previousRevision

/** The terminal agent's binding, with compatibility for caches written before bindings existed. */
fun AppAgentSettings.bindingFor(agentId: String): AppAgentBinding =
    bindings[agentId]
        ?: if (agentId == agent) {
            AppAgentBinding(provider = provider, model = model, effort = effort)
        } else {
            AppAgentBinding()
        }

/** Edits the selected terminal agent and mirrors the actual runner for old clients. */
fun agentBindingPatch(
    agent: AppAgentSettings,
    agentId: String,
    provider: String? = null,
    model: String? = null,
    effort: String? = null,
): AppAgentPartial {
    val binding = AppAgentBindingPartial(provider = provider, model = model, effort = effort)
    val mirrorsRunner = agent.agent == agentId
    return AppAgentPartial(
        bindings = mapOf(agentId to binding),
        provider = provider.takeIf { mirrorsRunner },
        model = model.takeIf { mirrorsRunner },
        effort = effort.takeIf { mirrorsRunner },
    )
}

/** A real catalog entry, or the legacy options shape rendered through the same picker. */
fun AppSettings.agentCatalogFor(agentId: String): AppAgentCatalog {
    options.agentCatalogs[agentId]?.let { return it }
    val providerIds = options.providers[agentId].orEmpty()
    val modelIds = options.models[agentId].orEmpty()
    if (providerIds.isNotEmpty() || modelIds.isNotEmpty()) {
        return AppAgentCatalog(
            id = agentId,
            label = terminalAgentLabelOr(agentId),
            providers = providerIds.map { AppCatalogProvider(id = it, label = it, keyActive = true) },
            models = modelIds.map { id ->
                val provider = providerIds.firstOrNull { id.startsWith("$it/") }
                    ?: providerIds.firstOrNull().orEmpty()
                AppCatalogModel(id = id, provider = provider, label = id, efforts = options.efforts)
            },
        )
    }
    return AppAgentCatalog(id = agentId, label = terminalAgentLabelOr(agentId), status = "loading")
}

fun AppSettings.terminalAgentLabelOr(agentId: String): String =
    options.terminalAgents.firstOrNull { it.id == agentId }?.label
        ?: options.agentCatalogs[agentId]?.label?.takeIf { it.isNotBlank() }
        ?: options.agents.firstOrNull { it.id == agentId }?.label
        ?: agentId

/** Whether the server explicitly supports phone turns for the selected terminal agent. */
fun AppSettings.selectedTerminalSupportsPhoneTurns(): Boolean {
    val definition = options.agents.firstOrNull { it.id == agent.terminalAgentId } ?: return true
    // Older servers only sent the shared turnSupported flag. New servers always
    // carry the per-surface object; no agent id is inferred here.
    return definition.turnSupportedBySurface?.phone ?: definition.turnSupported
}
