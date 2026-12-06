package com.idupi.app.domain.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentCatalogLogicTest {

    private val openAi = AppCatalogModel(
        id = "openai/gpt-5.4",
        provider = "openai",
        label = "GPT-5.4",
        efforts = listOf("low", "medium", "high"),
    )
    private val anthropic = AppCatalogModel(
        id = "anthropic/claude-sonnet-5-5",
        provider = "anthropic",
        label = "Claude Sonnet 5.5",
        efforts = emptyList(),
    )
    private val catalog = AppAgentCatalog(
        id = "opencode",
        label = "OpenCode",
        providers = listOf(
            AppCatalogProvider(id = "openai", label = "OpenAI", keyActive = true),
            AppCatalogProvider(id = "google", label = "Google", keyActive = false),
            AppCatalogProvider(id = "anthropic", label = "Anthropic", keyActive = true),
        ),
        models = listOf(
            openAi,
            anthropic,
            openAi.copy(id = "google/gemini-3", provider = "google"),
        ),
    )

    @Test
    fun `providers keep catalog order and require an active key`() {
        assertEquals(
            listOf("openai", "anthropic"),
            providersWithActiveKeys(catalog).map { it.id },
        )
    }

    @Test
    fun `models exclude inactive providers and filter by label id or provider`() {
        assertEquals(listOf(openAi), modelsForProvider(catalog, "openai"))
        assertTrue(modelsForProvider(catalog, "google").isEmpty())
        assertEquals(listOf(openAi), filterCatalogModels(listOf(openAi, anthropic), " gpt-5 "))
        assertEquals(listOf(openAi), filterCatalogModels(listOf(openAi, anthropic), "OPENAI"))
        assertEquals(listOf(anthropic), filterCatalogModels(listOf(openAi, anthropic), "anthropic"))
    }

    @Test
    fun `model changes prefer high then the middle effort then the first`() {
        assertEquals("high", effortForModelChange(openAi))
        assertEquals("high", effortForModelChange(openAi.copy(efforts = listOf("minimal", "low", "high"))))
        assertEquals(
            "medium",
            effortForModelChange(openAi.copy(efforts = listOf("minimal", "low", "medium", "xhigh", "max"))),
        )
        assertEquals(
            "medium",
            effortForModelChange(openAi.copy(efforts = listOf("minimal", "low", "medium", "xhigh"))),
        )
        assertEquals("minimal", effortForModelChange(openAi.copy(efforts = listOf("minimal"))))
        assertEquals("", effortForModelChange(anthropic))
    }

    @Test
    fun `binding helper falls back to the legacy fields only for the turn runner`() {
        val agent = AppAgentSettings(
            agent = "claude",
            provider = "anthropic",
            model = "claude-sonnet-5-5",
            effort = "medium",
            terminalAgentId = "opencode",
            bindings = mapOf("opencode" to AppAgentBinding("openai", "openai/gpt-5.4", "high")),
        )

        assertEquals(AppAgentBinding("openai", "openai/gpt-5.4", "high"), agent.bindingFor("opencode"))
        assertEquals(
            AppAgentBinding("anthropic", "claude-sonnet-5-5", "medium"),
            agent.bindingFor("claude"),
        )
        assertEquals(AppAgentBinding(), agent.bindingFor("pi"))
    }

    @Test
    fun `selected binding patches mirror legacy fields only for the turn runner`() {
        val patch = agentBindingPatch(
            agent = AppAgentSettings(agent = "claude", terminalAgentId = "opencode"),
            agentId = "opencode",
            provider = "openai",
            model = "openai/gpt-5.4",
            effort = "high",
        )
        val runnerPatch = agentBindingPatch(
            agent = AppAgentSettings(agent = "claude", terminalAgentId = "claude"),
            agentId = "claude",
            provider = "anthropic",
            model = "claude-sonnet-5-5",
            effort = "high",
        )

        assertNull(patch.provider)
        assertNull(patch.model)
        assertNull(patch.effort)
        assertEquals(
            AppAgentBindingPartial(provider = "openai", model = "openai/gpt-5.4", effort = "high"),
            patch.bindings?.get("opencode"),
        )
        assertEquals("anthropic", runnerPatch.provider)
        assertEquals("claude-sonnet-5-5", runnerPatch.model)
        assertEquals("high", runnerPatch.effort)
        assertEquals("high", runnerPatch.bindings?.get("claude")?.effort)
    }

    @Test
    fun `catalog refreshes only when the revision increases`() {
        assertTrue(shouldRefetchCatalog(previousRevision = 3, nextRevision = 4))
        assertEquals(false, shouldRefetchCatalog(previousRevision = 4, nextRevision = 4))
        assertEquals(false, shouldRefetchCatalog(previousRevision = 4, nextRevision = 3))
        assertEquals(false, shouldRefetchCatalog(previousRevision = null, nextRevision = 3))
        assertEquals(false, shouldRefetchCatalog(previousRevision = 3, nextRevision = null))
    }
}
