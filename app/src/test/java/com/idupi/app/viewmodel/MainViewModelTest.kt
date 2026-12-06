package com.idupi.app.viewmodel

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.MainDispatcherRule
import com.idupi.app.data.settings.AppSettingsSync
import com.idupi.app.data.settings.InMemorySettingsRepository
import com.idupi.app.domain.model.AppAgentBinding
import com.idupi.app.domain.model.AppAgentCatalog
import com.idupi.app.domain.model.AppAgentCatalogResponse
import com.idupi.app.domain.model.AppAgentSettings
import com.idupi.app.domain.model.AppCatalogModel
import com.idupi.app.domain.model.AppCatalogProvider
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppSettingsOptions
import com.idupi.app.domain.model.ServerStatus
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class MainViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var fake: FakeIduPiClient

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
    }

    private fun createViewModel(settings: InMemorySettingsRepository = InMemorySettingsRepository()) =
        MainViewModel(FakeClientSource(fake), settings)

    @Test
    fun `init loads status from client via refreshStatus`() = runTest {
        fake.statusToReturn = ServerStatus(
            connected = true, pcName = "pc-1", project = "proj-1", agent = "agent-1",
            busy = false, queueSize = 2
        )

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertEquals(fake.statusToReturn, viewModel.status.value)
        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `refreshStatus sets errorMessage when client throws`() = runTest {
        fake.failWith = RuntimeException("network down")

        val viewModel = createViewModel()
        advanceUntilIdle()

        assertNotNull(viewModel.errorMessage.value)
        assertTrue(viewModel.errorMessage.value!!.contains("network down"))
    }

    @Test
    fun `clearError resets errorMessage to null`() = runTest {
        fake.failWith = RuntimeException("boom")
        val viewModel = createViewModel()
        advanceUntilIdle()
        assertNotNull(viewModel.errorMessage.value)

        viewModel.clearError()

        assertNull(viewModel.errorMessage.value)
    }

    @Test
    fun `theme settings are exposed from the repository and setters persist`() = runTest {
        val settings = InMemorySettingsRepository()
        val viewModel = createViewModel(settings)
        advanceUntilIdle()

        viewModel.setThemeMode(ThemeMode.LIGHT)
        viewModel.setThemePreset(ThemePreset.AMBER)
        advanceUntilIdle()

        assertEquals(ThemeMode.LIGHT, viewModel.themeSettings.value.mode)
        assertEquals(ThemePreset.AMBER, viewModel.themeSettings.value.preset)
        assertEquals(ThemeMode.LIGHT, settings.themeSettings.first().mode)
    }

    @Test
    fun `theme setter pushes through AppSettingsSync when it is installed`() = runTest {
        val settings = InMemorySettingsRepository()
        val sync = AppSettingsSync(FakeClientSource(fake), settings)
        val viewModel = MainViewModel(FakeClientSource(fake), settings, sync)
        advanceUntilIdle()

        viewModel.setThemeMode(ThemeMode.LIGHT)
        advanceUntilIdle()

        assertEquals("LIGHT", fake.appSettingsPuts.last().theme?.mode)
        assertEquals(ThemeMode.LIGHT, settings.themeSettings.first().mode)
    }

    @Test
    fun `agent setters push the shared agent fields`() = runTest {
        val settings = InMemorySettingsRepository()
        val sync = AppSettingsSync(FakeClientSource(fake), settings)
        val viewModel = MainViewModel(FakeClientSource(fake), settings, sync)
        advanceUntilIdle()

        viewModel.setAgentModel("claude-opus-5-5")
        viewModel.setAgentEffort("high")
        viewModel.setTerminalAgent("opencode")
        advanceUntilIdle()

        assertEquals("claude-opus-5-5", fake.appSettingsPuts[0].agent?.model)
        assertEquals("high", fake.appSettingsPuts[1].agent?.effort)
        assertEquals("opencode", fake.appSettingsPuts[2].agent?.terminalAgentId)
    }

    @Test
    fun `provider and model choices update the selected terminal binding immediately`() = runTest {
        val catalog = AppAgentCatalog(
            id = "opencode",
            label = "OpenCode",
            providers = listOf(
                AppCatalogProvider("anthropic", "Anthropic", keyActive = true),
                AppCatalogProvider("openai", "OpenAI", keyActive = true),
            ),
            models = listOf(
                AppCatalogModel("anthropic/sonnet", "anthropic", "Sonnet", efforts = emptyList()),
                AppCatalogModel("openai/gpt-5.4", "openai", "GPT-5.4", efforts = listOf("low", "high")),
                AppCatalogModel("openai/gpt-5.5", "openai", "GPT-5.5", efforts = listOf("low", "high")),
            ),
        )
        val body = AppSettings(
            revision = 7,
            catalogRevision = 1,
            agent = AppAgentSettings(
                agent = "claude",
                terminalAgentId = "opencode",
                bindings = mapOf(
                    "opencode" to AppAgentBinding("anthropic", "anthropic/sonnet", ""),
                ),
            ),
            options = AppSettingsOptions(agentCatalogs = mapOf("opencode" to catalog)),
        )
        fake.appSettingsToReturn = body
        fake.agentCatalogToReturn = AppAgentCatalogResponse(catalogRevision = 1, agents = listOf(catalog))
        val repository = InMemorySettingsRepository(
            initialAppSettingsCache = Json.encodeToString(AppSettings.serializer(), body),
        )
        val sync = AppSettingsSync(FakeClientSource(fake), repository)
        sync.start(backgroundScope)
        val viewModel = MainViewModel(FakeClientSource(fake), repository, sync)
        advanceUntilIdle()

        viewModel.setAgentProvider("openai")
        advanceUntilIdle()
        viewModel.setAgentModel("openai/gpt-5.5")
        advanceUntilIdle()

        assertEquals(listOf(7, 8), fake.appSettingsPuts.map { it.baseRevision })
        val providerPatch = fake.appSettingsPuts[0].agent!!
        assertEquals("openai", providerPatch.bindings?.get("opencode")?.provider)
        assertEquals("openai/gpt-5.4", providerPatch.bindings?.get("opencode")?.model)
        assertEquals("high", providerPatch.bindings?.get("opencode")?.effort)
        val modelPatch = fake.appSettingsPuts[1].agent!!
        assertEquals("openai/gpt-5.5", modelPatch.bindings?.get("opencode")?.model)
        assertEquals("high", modelPatch.bindings?.get("opencode")?.effort)
        assertNull(providerPatch.provider)
        assertNull(modelPatch.provider)
        assertNull(modelPatch.model)
        assertNull(modelPatch.effort)
        assertEquals("anthropic", sync.settings.value.agent.provider)
        assertEquals("claude-sonnet-5-5", sync.settings.value.agent.model)
    }
}
