package com.idupi.app.data.settings

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.domain.model.AppAgentSettings
import com.idupi.app.domain.model.AppAgentCatalog
import com.idupi.app.domain.model.AppAgentCatalogResponse
import com.idupi.app.domain.model.AppCatalogModel
import com.idupi.app.domain.model.AppCatalogProvider
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppSettingsOptions
import com.idupi.app.domain.model.AppTerminalAgentOption
import com.idupi.app.domain.model.AppTheme
import com.idupi.app.domain.model.AppThemePartial
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.toAppThemeColors
import com.idupi.app.domain.model.toThemeColors
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Server-authoritative sync (desk-phone parity P3): apply on a frame, optimistic
 * write with rollback, the offline queue that flushes on reconnect and the 409
 * refetch-and-retry path.
 */
class AppSettingsSyncTest {

    private lateinit var fake: FakeIduPiClient
    private val syncScopes = mutableListOf<CoroutineScope>()

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
    }

    @After
    fun tearDown() {
        syncScopes.forEach { it.cancel() }
        syncScopes.clear()
    }

    private fun server(
        revision: Int,
        mode: String = "DARK",
        preset: String = "INDIGO",
        model: String = "claude-sonnet-5-5",
    ): AppSettings = AppSettings(
        revision = revision,
        theme = AppTheme(mode = mode, preset = preset),
        agent = AppAgentSettings(model = model),
        options = AppSettingsOptions(
            terminalAgents = listOf(
                AppTerminalAgentOption(id = "claude", label = "Claude Code", available = true),
            ),
        ),
    )

    private fun sync(repository: SettingsRepository): AppSettingsSync =
        AppSettingsSync(FakeClientSource(fake), repository)

    /** R11: the owner's palette, deliberately different from the factory default. */
    private fun customLocal(): ThemeSettings = ThemeSettings(
        mode = ThemeMode.CUSTOM,
        preset = ThemePreset.INDIGO,
        custom = ThemeColors(
            accentArgb = 0xFF22C55E.toInt(),
            backgroundArgb = 0xFF101820.toInt(),
            cardArgb = 0xFF1C2A36.toInt(),
            textArgb = 0xFFE2E8F0.toInt(),
        ),
    )

    /** Subscribes eagerly so a synthetic frame reaches the collector at once. */
    private fun TestScope.startSync(sync: AppSettingsSync): AppSettingsSync {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        syncScopes += scope
        sync.start(scope)
        return sync
    }

    @Test
    fun `a settings frame applies the server theme and agent to DataStore`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 3, mode = "LIGHT", preset = "AMBER"))
        advanceUntilIdle()

        assertEquals(3, sync.settings.value.revision)
        assertEquals("LIGHT", sync.settings.value.theme.mode)
        assertEquals(ThemeMode.LIGHT, repository.themeSettings.first().mode)
        assertEquals(ThemePreset.AMBER, repository.themeSettings.first().preset)
        assertTrue(repository.appSettingsCache.first().contains("\"revision\":3"))
        assertFalse(sync.offline.value)
    }

    @Test
    fun `a rejected theme change rolls the optimistic value back`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        fake.appSettingsPutFailures += IduPiHttpException(
            statusCode = 400,
            url = "/api/v1/app-settings",
            message = "invalid settings",
            code = "INVALID_SETTINGS",
        )

        sync.updateTheme(AppThemePartial(mode = "LIGHT"))

        assertEquals(ThemeMode.DARK, repository.themeSettings.first().mode)
        assertEquals("DARK", sync.settings.value.theme.mode)
        assertEquals(AppSettingsSync.MESSAGE_SAVE_FAILED, sync.error.value)
    }

    @Test
    fun `an unreachable server keeps the change queued and flushes on reconnect`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()
        fake.appSettingsToReturn = server(revision = 4)
        fake.emitAppSettings(fake.appSettingsToReturn)
        advanceUntilIdle()

        fake.appSettingsPutFailures += IOException("offline")
        sync.updateTheme(AppThemePartial(mode = "LIGHT"))

        assertTrue(sync.offline.value)
        assertEquals(ThemeMode.LIGHT, repository.themeSettings.first().mode)
        assertEquals("LIGHT", fake.appSettingsPuts.last().theme?.mode)

        // The stream reconnects with the server's revision; the queue goes out.
        fake.emitAppSettings(fake.appSettingsToReturn)
        advanceUntilIdle()

        assertEquals(2, fake.appSettingsPuts.size)
        assertEquals(4, fake.appSettingsPuts.last().baseRevision)
        assertEquals("LIGHT", fake.appSettingsPuts.last().theme?.mode)
        assertEquals(ThemeMode.LIGHT, repository.themeSettings.first().mode)
        assertFalse(sync.offline.value)
        assertEquals(5, sync.settings.value.revision)
    }

    @Test
    fun `a 409 refetches the revision and re-applies the same patch`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()
        fake.appSettingsToReturn = server(revision = 5)
        fake.emitAppSettings(fake.appSettingsToReturn)
        advanceUntilIdle()

        fake.appSettingsPutFailures += IduPiHttpException(
            statusCode = 409,
            url = "/api/v1/app-settings",
            message = "stale revision",
            code = "STALE_REVISION",
        )
        // Another device moved the server to revision 9 before the retry.
        fake.appSettingsToReturn = server(revision = 9)

        sync.updateTheme(AppThemePartial(preset = "EMERALD"))
        advanceUntilIdle()

        assertEquals(2, fake.appSettingsPuts.size)
        assertEquals(5, fake.appSettingsPuts[0].baseRevision)
        assertEquals(9, fake.appSettingsPuts[1].baseRevision)
        assertEquals("EMERALD", fake.appSettingsPuts[1].theme?.preset)
        assertEquals(10, sync.settings.value.revision)
        assertEquals(ThemePreset.EMERALD, repository.themeSettings.first().preset)
    }

    @Test
    fun `an agent change is pushed without touching the theme`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        val body = server(revision = 2)
        fake.appSettingsToReturn = body

        sync.updateAgent(
            com.idupi.app.domain.model.AppAgentPartial(
                model = "claude-opus-5-5",
                effort = "high",
            ),
        )

        assertEquals("claude-opus-5-5", fake.appSettingsPuts.last().agent?.model)
        assertEquals("high", fake.appSettingsPuts.last().agent?.effort)
        assertNull(fake.appSettingsPuts.last().theme)
        assertEquals(ThemeMode.DARK, repository.themeSettings.first().mode)
    }

    // --- Agent catalog ----------------------------------------------------

    private fun catalog(revision: Int, model: String) = AppAgentCatalogResponse(
        catalogRevision = revision,
        agents = listOf(
            AppAgentCatalog(
                id = "opencode",
                label = "OpenCode",
                providers = listOf(
                    AppCatalogProvider(id = "openai", label = "OpenAI", keyActive = true),
                ),
                models = listOf(
                    AppCatalogModel(
                        id = model,
                        provider = "openai",
                        label = model,
                        efforts = listOf("low", "high"),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun `a new catalog revision refetches once and preserves the last known options`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        fake.agentCatalogToReturn = catalog(revision = 1, model = "openai/old")
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 2).copy(catalogRevision = 1))
        advanceUntilIdle()
        assertEquals(1, fake.agentCatalogCalls)

        fake.agentCatalogToReturn = catalog(revision = 2, model = "openai/new")
        fake.emitAppSettings(server(revision = 2).copy(catalogRevision = 2))
        advanceUntilIdle()

        assertEquals(2, fake.agentCatalogCalls)
        assertEquals("openai/new", sync.settings.value.options.agentCatalogs["opencode"]?.models?.single()?.id)
        assertEquals(2, sync.settings.value.catalogRevision)
        assertFalse(sync.catalogReadState.value.loading)
        assertNull(sync.catalogReadState.value.errorAgentId)

        fake.emitAppSettings(server(revision = 2).copy(catalogRevision = 2))
        advanceUntilIdle()
        assertEquals(2, fake.agentCatalogCalls)
    }

    @Test
    fun `a missing catalog endpoint leaves the legacy settings behaviour intact`() = runTest {
        val repository = InMemorySettingsRepository()
        val sync = sync(repository)
        fake.agentCatalogGetFailures += IduPiHttpException(
            statusCode = 404,
            url = "/api/v1/agent-catalog",
            message = "not found",
            code = "NOT_FOUND",
        )
        val legacy = server(revision = 3).copy(
            options = AppSettingsOptions(
                providers = mapOf("claude" to listOf("anthropic")),
                models = mapOf("claude" to listOf("claude-sonnet-5-5")),
                efforts = listOf("low", "medium", "high"),
            ),
        )
        startSync(sync)
        advanceUntilIdle()
        fake.emitAppSettings(legacy)
        advanceUntilIdle()

        assertTrue(sync.catalogReadState.value.unsupported)
        assertFalse(sync.catalogReadState.value.loading)
        assertNull(sync.catalogReadState.value.errorAgentId)
        assertEquals(listOf("anthropic"), sync.settings.value.options.providers["claude"])
        assertEquals(listOf("claude-sonnet-5-5"), sync.settings.value.options.models["claude"])
        assertEquals("claude-sonnet-5-5", sync.settings.value.agent.model)
        assertEquals(ThemeSettings(), repository.themeSettings.first())
    }

    // --- R11 theme loss -----------------------------------------------------

    @Test
    fun `first sync at revision 0 seeds the server with the local custom theme`() = runTest {
        val local = customLocal()
        val repository = InMemorySettingsRepository(initial = local)
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 0))
        advanceUntilIdle()

        val put = fake.appSettingsPuts.single()
        assertEquals(0, put.baseRevision)
        assertEquals("CUSTOM", put.theme?.mode)
        assertEquals(local.custom.toAppThemeColors(), put.theme?.custom)
        assertEquals(local, repository.themeSettings.first())
        assertTrue(repository.appSettingsSeeded.first())
        assertEquals(1, sync.settings.value.revision)
    }

    @Test
    fun `first sync at revision 0 seeds a non-default local terminal agent`() = runTest {
        val repository = InMemorySettingsRepository(
            initialTerminalAgentPreferences = TerminalAgentPreferences(defaultAgentId = "opencode"),
        )
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 0))
        advanceUntilIdle()

        val put = fake.appSettingsPuts.single()
        assertEquals("opencode", put.agent?.terminalAgentId)
        assertNull(put.theme)
        assertEquals("opencode", sync.settings.value.agent.terminalAgentId)
    }

    @Test
    fun `a revision above zero still applies the server mode and preset`() = runTest {
        val local = customLocal()
        val repository = InMemorySettingsRepository(initial = local)
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 3, mode = "LIGHT", preset = "AMBER"))
        advanceUntilIdle()

        assertTrue(fake.appSettingsPuts.isEmpty())
        assertEquals(ThemeMode.LIGHT, repository.themeSettings.first().mode)
        assertEquals(ThemePreset.AMBER, repository.themeSettings.first().preset)
        // The palette is kept for the next switch back to CUSTOM.
        assertEquals(local.custom, repository.themeSettings.first().custom)
    }

    @Test
    fun `a non-CUSTOM server theme never overwrites the local custom ARGB values`() = runTest {
        val local = customLocal()
        val repository = InMemorySettingsRepository(initial = local)
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.emitAppSettings(server(revision = 2, mode = "DARK", preset = "INDIGO"))
        advanceUntilIdle()

        assertEquals(ThemeMode.DARK, repository.themeSettings.first().mode)
        assertEquals(local.custom, repository.themeSettings.first().custom)
        assertEquals(local.custom, sync.settings.value.theme.custom.toThemeColors())
    }

    @Test
    fun `switching back to CUSTOM pushes the local palette`() = runTest {
        val local = customLocal()
        val repository = InMemorySettingsRepository(initial = local)
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        // The desk wrote a non-CUSTOM theme to the server first.
        fake.appSettingsToReturn = server(revision = 2, mode = "LIGHT", preset = "AMBER")
        fake.emitAppSettings(fake.appSettingsToReturn)
        advanceUntilIdle()
        assertEquals(ThemeMode.LIGHT, repository.themeSettings.first().mode)

        sync.updateTheme(AppThemePartial(mode = "CUSTOM"))
        advanceUntilIdle()

        val put = fake.appSettingsPuts.last()
        assertEquals("CUSTOM", put.theme?.mode)
        assertEquals(local.custom.toAppThemeColors(), put.theme?.custom)
        assertEquals(ThemeMode.CUSTOM, repository.themeSettings.first().mode)
        assertEquals(local.custom, repository.themeSettings.first().custom)
    }

    @Test
    fun `a first sync while offline seeds when the stream reconnects`() = runTest {
        val local = customLocal()
        val repository = InMemorySettingsRepository(initial = local)
        val sync = sync(repository)
        startSync(sync)
        advanceUntilIdle()

        fake.appSettingsPutFailures += IOException("offline")
        fake.emitAppSettings(server(revision = 0))
        advanceUntilIdle()

        assertTrue(sync.offline.value)
        assertEquals(1, fake.appSettingsPuts.size)
        assertEquals(local, repository.themeSettings.first())

        fake.emitAppSettings(server(revision = 0))
        advanceUntilIdle()

        assertEquals(2, fake.appSettingsPuts.size)
        assertEquals(0, fake.appSettingsPuts.last().baseRevision)
        assertEquals("CUSTOM", fake.appSettingsPuts.last().theme?.mode)
        assertEquals(local, repository.themeSettings.first())
        assertFalse(sync.offline.value)
        assertTrue(repository.appSettingsSeeded.first())
        assertEquals(1, sync.settings.value.revision)
    }
}
