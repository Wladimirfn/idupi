package com.idupi.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.idupi.app.domain.model.FinanceSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Finance settings contract (finance ledger S6): OFF by default, the per-app
 * choice and the master switch survive a restart.
 */
class FinanceSettingsDataStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var scope: CoroutineScope
    private lateinit var repo: DataStoreSettingsRepository

    @Before
    fun setUp() {
        file = tempFolder.newFile("settings.preferences_pb")
        file.delete()
        scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        repo = DataStoreSettingsRepository(createStore())
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    private fun createStore(): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(scope = scope) { file }

    private fun reopen(): DataStoreSettingsRepository {
        scope.cancel()
        scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        repo = DataStoreSettingsRepository(createStore())
        return repo
    }

    @Test
    fun `an empty DataStore keeps finance capture disabled`() = runTest {
        assertEquals(FinanceSettings(), repo.financeSettings.first())
        assertFalse(repo.financeSettings.first().enabled)
    }

    @Test
    fun `the master switch and per-app choice persist`() = runTest {
        repo.setFinanceFromNotificationsEnabled(true)
        repo.setFinanceAppEnabled("banco_falabella", enabled = false)
        repo.setFinanceAppEnabled("tenpo", enabled = true)

        val reopened = reopen().financeSettings.first()

        assertTrue(reopened.enabled)
        assertEquals(setOf("banco_falabella"), reopened.disabledApps)
    }

    @Test
    fun `enabling an app removes its disabled entry`() = runTest {
        repo.setFinanceAppEnabled("tenpo", enabled = false)
        repo.setFinanceAppEnabled("tenpo", enabled = true)

        assertTrue(repo.financeSettings.first().disabledApps.isEmpty())
    }

    @Test
    fun `a setting written before finance existed still loads`() = runTest {
        // An upgraded install has inbox keys but no finance keys.
        repo.setInboxAutoReplyEnabled(true)

        val settings = repo.financeSettings.first()

        assertEquals(FinanceSettings(), settings)
    }
}
