package com.idupi.app.data.settings

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.data.remote.IduPiHttpException
import com.idupi.app.domain.model.AppAgentSettings
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppSettingsOptions
import com.idupi.app.domain.model.AppTerminalAgentOption
import com.idupi.app.domain.model.AppTheme
import com.idupi.app.domain.model.AppThemePartial
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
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
}
