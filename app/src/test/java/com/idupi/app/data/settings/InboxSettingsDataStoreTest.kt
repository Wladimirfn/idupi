package com.idupi.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxSettings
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
 * Persistence contract for the phone-side Alertas settings (phone-inbox T2).
 *
 * These values drive what gets captured and when the phone interrupts the
 * owner, so they MUST survive an app restart. A second repository instance over
 * the same file is how that invariant is pinned without an Android Context,
 * exactly like [DataStoreSettingsRepositoryTest] does for the theme.
 */
class InboxSettingsDataStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var file: File
    private lateinit var scope: CoroutineScope
    private lateinit var store: DataStore<Preferences>
    private lateinit var repo: DataStoreSettingsRepository

    @Before
    fun setUp() {
        file = tempFolder.newFile("settings.preferences_pb")
        file.delete()
        scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob())
        store = createStore()
        repo = DataStoreSettingsRepository(store)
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
        store = createStore()
        repo = DataStoreSettingsRepository(store)
        return repo
    }

    @Test
    fun `an empty DataStore follows the default apps and leaves auto-reply off`() = runTest {
        val settings = repo.inboxSettings.first()

        assertEquals(InboxApp.defaultFollowedIds, settings.followedApps)
        assertEquals(6, settings.followedApps.size)
        assertTrue(settings.followedApps.containsAll(setOf("whatsapp", "messenger", "telegram")))
        assertEquals(15, settings.reminderIntervalMinutes)
        assertEquals(InboxImportance.HIGH, settings.remindMinImportance)
        assertFalse(settings.autoReplyEnabled)
        assertEquals(30, settings.autoReplyDelayMinutes)
        assertEquals(InboxSettings.DEFAULT_AUTO_REPLY_TEMPLATE, settings.autoReplyTemplate)
    }

    @Test
    fun `every inbox setting persists across a new repository instance`() = runTest {
        repo.setInboxFollowedApps(setOf(InboxApp.WHATSAPP.id, InboxApp.OUTLOOK.id))
        repo.setInboxReminderIntervalMinutes(5)
        repo.setInboxRemindMinImportance(InboxImportance.MEDIUM)
        repo.setInboxAutoReplyEnabled(true)
        repo.setInboxAutoReplyDelayMinutes(10)
        repo.setInboxAutoReplyTemplate("Estoy en una reunion, te escribo luego.")

        val reopened = reopen().inboxSettings.first()

        assertEquals(setOf("whatsapp", "outlook"), reopened.followedApps)
        assertEquals(5, reopened.reminderIntervalMinutes)
        assertEquals(InboxImportance.MEDIUM, reopened.remindMinImportance)
        assertTrue(reopened.autoReplyEnabled)
        assertEquals(10, reopened.autoReplyDelayMinutes)
        assertEquals("Estoy en una reunion, te escribo luego.", reopened.autoReplyTemplate)
    }

    @Test
    fun `monitoring nothing is a real choice and survives a reopen`() = runTest {
        repo.setInboxFollowedApps(emptySet())

        assertTrue(reopen().inboxSettings.first().followedApps.isEmpty())
    }

    @Test
    fun `writing one inbox key keeps the other choices intact`() = runTest {
        repo.setInboxFollowedApps(setOf(InboxApp.GMAIL.id))
        repo.setInboxAutoReplyEnabled(true)
        repo.setInboxAutoReplyTemplate("Plantilla propia")

        repo.setInboxReminderIntervalMinutes(45)

        val settings = repo.inboxSettings.first()
        assertEquals(45, settings.reminderIntervalMinutes)
        assertEquals(setOf(InboxApp.GMAIL.id), settings.followedApps)
        assertTrue(settings.autoReplyEnabled)
        assertEquals("Plantilla propia", settings.autoReplyTemplate)
    }

    @Test
    fun `an unknown stored importance falls back to high`() = runTest {
        store.edit { prefs ->
            prefs[DataStoreSettingsRepository.INBOX_REMIND_MIN_IMPORTANCE_KEY] = "urgent"
        }

        assertEquals(InboxImportance.HIGH, repo.inboxSettings.first().remindMinImportance)
    }

    @Test
    fun `a zero reminder interval is clamped instead of persisted`() = runTest {
        repo.setInboxReminderIntervalMinutes(0)

        assertEquals(1, reopen().inboxSettings.first().reminderIntervalMinutes)
    }

    @Test
    fun `inbox settings do not disturb the theme and vice versa`() = runTest {
        repo.setInboxReminderIntervalMinutes(5)

        assertEquals(
            com.idupi.app.domain.model.ThemeSettings(),
            repo.themeSettings.first()
        )

        repo.setInboxReminderIntervalMinutes(20)
        assertEquals(20, repo.inboxSettings.first().reminderIntervalMinutes)
    }

    @Test
    fun `silenced conversations survive a restart and start empty`() = runTest {
        assertEquals(emptySet<String>(), repo.inboxSettings.first().silencedConversations)

        repo.setInboxSilencedConversations(setOf("whatsapp|Equipo", "telegram|Grupo"))

        assertEquals(
            setOf("whatsapp|Equipo", "telegram|Grupo"),
            reopen().inboxSettings.first().silencedConversations
        )
    }

    @Test
    fun `changing other settings keeps the silenced list`() = runTest {
        repo.setInboxSilencedConversations(setOf("whatsapp|Equipo"))

        repo.setInboxReminderIntervalMinutes(30)

        assertEquals(
            setOf("whatsapp|Equipo"),
            reopen().inboxSettings.first().silencedConversations
        )
    }

    @Test
    fun `clearing captured notifications from the shade is on by default`() = runTest {
        assertTrue(repo.inboxSettings.first().clearCapturedFromShade)
    }

    @Test
    fun `turning the shade clearing off survives a restart`() = runTest {
        repo.setInboxClearCapturedFromShade(false)

        assertFalse(reopen().inboxSettings.first().clearCapturedFromShade)
    }

    @Test
    fun `avisos solo de IDUPI is off by default`() = runTest {
        assertFalse(repo.inboxSettings.first().quietAlertsEnabled)
    }

    @Test
    fun `turning avisos solo de IDUPI on survives a restart`() = runTest {
        repo.setInboxQuietAlertsEnabled(true)

        assertTrue(reopen().inboxSettings.first().quietAlertsEnabled)
    }

    @Test
    fun `silenced chats remember when each one was added`() = runTest {
        repo.setInboxSilencedConversations(setOf("whatsapp|Equipo"))
        val firstSince = reopen().inboxSettings.first()
            .silencedSince
            .getValue("whatsapp|Equipo")
        assertTrue(firstSince > 0L)

        repo.setInboxSilencedConversations(setOf("whatsapp|Equipo", "telegram|Grupo"))
        val second = repo.inboxSettings.first()

        assertEquals(firstSince, second.silencedSince["whatsapp|Equipo"])
        assertTrue(second.silencedSince.getValue("telegram|Grupo") > 0L)
    }

    @Test
    fun `a key set written before the dates existed migrates once`() = runTest {
        store.edit { prefs ->
            prefs[DataStoreSettingsRepository.INBOX_SILENCED_CONVERSATIONS_KEY] =
                setOf("whatsapp|Equipo", "telegram|Grupo")
        }

        repo.migrateSilencedSince(nowMillis = 1_700_000_000_000L)

        val settings = reopen().inboxSettings.first()
        assertEquals(
            setOf("whatsapp|Equipo", "telegram|Grupo"),
            settings.silencedConversations
        )
        assertEquals(
            mapOf(
                "whatsapp|Equipo" to 1_700_000_000_000L,
                "telegram|Grupo" to 1_700_000_000_000L,
            ),
            settings.silencedSince
        )
    }

    @Test
    fun `app and type rules default to empty and persist`() = runTest {
        val defaults = repo.inboxSettings.first()
        assertEquals(emptySet<String>(), defaults.silencedApps)
        assertEquals(emptySet<String>(), defaults.silencedTypes)
        assertEquals(emptySet<String>(), defaults.vipApps)
        assertEquals(emptySet<String>(), defaults.vipConversations)
        assertEquals(emptySet<String>(), defaults.vipTypes)

        repo.setInboxSilencedApps(setOf("whatsapp", "com.example.news"))
        repo.setInboxSilencedTypes(setOf("promotion"))
        repo.setInboxVipApps(setOf("telegram"))
        repo.setInboxVipConversations(setOf("whatsapp|Ana"))
        repo.setInboxVipTypes(setOf("social_group"))

        val reopened = reopen().inboxSettings.first()
        assertEquals(setOf("whatsapp", "com.example.news"), reopened.silencedApps)
        assertEquals(setOf("promotion"), reopened.silencedTypes)
        assertEquals(setOf("telegram"), reopened.vipApps)
        assertEquals(setOf("whatsapp|Ana"), reopened.vipConversations)
        assertEquals(setOf("social_group"), reopened.vipTypes)
    }

    @Test
    fun `hiding filtered notifications is on by default and persists`() = runTest {
        assertTrue(repo.inboxSettings.first().hideFilteredFromShade)

        repo.setInboxHideFilteredFromShade(false)

        assertFalse(reopen().inboxSettings.first().hideFilteredFromShade)
    }

    @Test
    fun `legacy DataStore without the new keys still loads the silent chats as conversation rules`() = runTest {
        // Simulates an install written before B3/B5: only the old keys exist.
        store.edit { prefs ->
            prefs[DataStoreSettingsRepository.INBOX_SILENCED_CONVERSATIONS_KEY] =
                setOf("whatsapp|Equipo")
            prefs[DataStoreSettingsRepository.INBOX_CLEAR_CAPTURED_FROM_SHADE_KEY] = false
        }

        val settings = reopen().inboxSettings.first()

        assertEquals(setOf("whatsapp|Equipo"), settings.silencedConversations)
        assertEquals(emptySet<String>(), settings.silencedApps)
        assertEquals(emptySet<String>(), settings.vipConversations)
        assertTrue(settings.hideFilteredFromShade)
        assertFalse(settings.clearCapturedFromShade)
    }
}
