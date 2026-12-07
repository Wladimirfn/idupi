package com.idupi.app.domain.model

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The model picker must always show the selected terminal agent's own catalog.
 * The fixture is a trimmed copy of the live `GET /api/v1/app-settings` body.
 */
class AgentPickerCatalogTest {

    private val json = Json { ignoreUnknownKeys = true }

    private val live: AppSettings = json.decodeFromString(
        AppSettings.serializer(),
        checkNotNull(javaClass.classLoader?.getResource("agent-catalog/live-app-settings.json")) {
            "missing agent-catalog/live-app-settings.json fixture"
        }.readText(),
    )

    /** The badge as the server would answer it for this terminal agent. */
    private fun selected(agentId: String): AppSettings {
        // The server derives `agent.agent` from `terminalAgentId`: only Claude
        // and OpenCode run phone turns, every other agent runs its chat turns
        // through Claude (idupi-server docs/app-settings.md).
        val turnRunner = if (agentId in PHONE_TURN_AGENTS) agentId else "claude"
        return live.copy(
            agent = live.agent.copy(agent = turnRunner, terminalAgentId = agentId),
        )
    }

    private fun withCatalogEntry(agentId: String, entry: AppAgentCatalog): AppSettings {
        val base = selected(agentId)
        return base.copy(
            options = base.options.copy(
                agentCatalogs = base.options.agentCatalogs + (agentId to entry),
            ),
        )
    }

    private fun assertOwnCatalog(agentId: String, catalog: AppAgentCatalog) {
        val stored = live.options.agentCatalogs.getValue(agentId)
        val activeProviders = providersWithActiveKeys(stored).map { it.id }
        assertEquals("wrong catalog for $agentId", agentId, catalog.id)
        assertEquals(
            "wrong providers for $agentId",
            activeProviders,
            providersWithActiveKeys(catalog).map { it.id },
        )
        assertEquals(
            "wrong models for $agentId",
            stored.models.map { it.id },
            catalog.models.map { it.id },
        )
        assertTrue(
            "inactive provider model for $agentId",
            catalog.models.all { it.provider in activeProviders },
        )
    }

    @Test
    fun `the picker lists the selected agent's own models from the live fixture`() {
        live.options.terminalAgents.forEach { agent ->
            assertOwnCatalog(agent.id, selected(agent.id).agentPickerCatalog(agent.id))
        }
    }

    @Test
    fun `the picker groups opencode models under its active providers`() {
        val catalog = selected("opencode").agentPickerCatalog("opencode")
        val groups = groupedProviderModels(catalog)

        assertEquals(14, groups.size)
        assertEquals(catalog.models.size, groups.sumOf { it.models.size })
        groups.forEach { group ->
            assertTrue(group.models.isNotEmpty())
            assertTrue(group.models.all { it.provider == group.provider.id })
        }
        assertTrue(groups.any { it.provider.id == "google" })
        assertTrue(groups.any { it.provider.id == "openai" })
    }

    @Test
    fun `a single-provider agent has a single group`() {
        val groups = groupedProviderModels(selected("gemini").agentPickerCatalog("gemini"))

        assertEquals(1, groups.size)
        assertEquals("google", groups.single().provider.id)
        assertEquals(2, groups.single().models.size)
    }

    @Test
    fun `a missing catalog entry keeps the selected agent's own legacy models`() {
        live.options.terminalAgents.forEach { agent ->
            val body = selected(agent.id)
            val withoutEntry = body.copy(
                options = body.options.copy(
                    agentCatalogs = body.options.agentCatalogs - agent.id,
                ),
            )
            val catalog = withoutEntry.agentPickerCatalog(agent.id)
            val legacyProviders = live.options.providers.getValue(agent.id)
            val legacyModels = live.options.models.getValue(agent.id)

            assertEquals("fell back to another agent for ${agent.id}", agent.id, catalog.id)
            assertEquals(
                "wrong legacy providers for ${agent.id}",
                legacyProviders,
                providersWithActiveKeys(catalog).map { it.id },
            )
            assertEquals(
                "wrong legacy models for ${agent.id}",
                legacyModels,
                catalog.models.map { it.id },
            )
        }
    }

    @Test
    fun `an empty catalog entry keeps the selected agent's own legacy models`() {
        live.options.terminalAgents.forEach { agent ->
            val stored = live.options.agentCatalogs.getValue(agent.id)
            val empty = stored.copy(
                providers = emptyList(),
                models = emptyList(),
                status = "loading",
            )
            val catalog = withCatalogEntry(agent.id, empty).agentPickerCatalog(agent.id)
            val legacyProviders = live.options.providers.getValue(agent.id)
            val legacyModels = live.options.models.getValue(agent.id)

            assertEquals("fell back to another agent for ${agent.id}", agent.id, catalog.id)
            assertEquals(
                "wrong legacy providers for ${agent.id}",
                legacyProviders,
                providersWithActiveKeys(catalog).map { it.id },
            )
            assertEquals(
                "wrong legacy models for ${agent.id}",
                legacyModels,
                catalog.models.map { it.id },
            )
        }
    }

    @Test
    fun `selecting a model patches that model's own provider and effort`() {
        val opencode = selected("opencode")
        val model = opencode.options.agentCatalogs
            .getValue("opencode")
            .models
            .first { it.id == "openai/gpt-5.6-luna" }

        val patch = checkNotNull(opencode.bindingPatchForModel("opencode", model.id))

        assertEquals("openai", patch.bindings?.get("opencode")?.provider)
        assertEquals("openai/gpt-5.6-luna", patch.bindings?.get("opencode")?.model)
        assertEquals("high", patch.bindings?.get("opencode")?.effort)
        // OpenCode is the turn runner here, so the legacy mirror fields follow
        // the same binding; the agent-level fields are not a second source.
        assertEquals("openai", patch.provider)
        assertEquals("openai/gpt-5.6-luna", patch.model)
        assertEquals("high", patch.effort)
        assertNull(
            "a model outside the agent's catalog must not be written",
            selected("gemini").bindingPatchForModel("gemini", "coder-model"),
        )
    }

    private companion object {
        /** Only these agents run phone turns today (idupi-server docs/app-settings.md). */
        val PHONE_TURN_AGENTS = setOf("claude", "opencode")
    }
}
