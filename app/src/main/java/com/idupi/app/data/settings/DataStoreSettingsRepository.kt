package com.idupi.app.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import com.idupi.app.data.calendar.CalendarViewMode
import com.idupi.app.domain.model.BubbleAlertLevel
import com.idupi.app.domain.model.FinanceSettings
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxSettings
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeDefaults
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * DataStore-backed [SettingsRepository] for the app theme (T9), the phone-side
 * Alertas settings (phone-inbox T2) and the phone status reporting switch
 * (phone-agent T2).
 *
 * Every value has a safe default, so a fresh install and an install upgrading
 * from a build without these keys both land on dark + Índigo instead of
 * crashing or rendering an undefined palette. Each setter writes one key, which
 * keeps unrelated choices intact (changing the mode must not reset the custom
 * swatches, and changing the reminder interval must not reset the followed
 * apps).
 */
class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {

    override val themeSettings: Flow<ThemeSettings> =
        dataStore.data.map { prefs ->
            ThemeSettings(
                mode = enumValue(prefs[THEME_MODE_KEY], ThemeMode.DARK),
                preset = enumValue(prefs[THEME_PRESET_KEY], ThemePreset.INDIGO),
                custom = ThemeColors(
                    accentArgb = prefs[THEME_CUSTOM_ACCENT_KEY] ?: ThemeDefaults.accentArgb,
                    backgroundArgb = prefs[THEME_CUSTOM_BACKGROUND_KEY] ?: ThemeDefaults.backgroundArgb,
                    cardArgb = prefs[THEME_CUSTOM_CARD_KEY] ?: ThemeDefaults.cardArgb,
                    textArgb = prefs[THEME_CUSTOM_TEXT_KEY] ?: ThemeDefaults.textArgb,
                ),
            )
        }

    override val inboxSettings: Flow<InboxSettings> =
        dataStore.data.map { prefs ->
            InboxSettings(
                // An empty stored set is a real choice ("follow nothing"), so
                // only a missing key falls back to the default follow list.
                followedApps = (prefs[INBOX_FOLLOWED_APPS_KEY] ?: InboxApp.defaultFollowedIds)
                    .toSet(),
                reminderIntervalMinutes = prefs[INBOX_REMINDER_INTERVAL_KEY]
                    ?: InboxSettings.DEFAULT_REMINDER_INTERVAL_MINUTES,
                remindMinImportance = InboxSettings.normalizeImportance(
                    prefs[INBOX_REMIND_MIN_IMPORTANCE_KEY] ?: InboxImportance.HIGH
                ),
                autoReplyEnabled = prefs[INBOX_AUTO_REPLY_ENABLED_KEY] ?: false,
                autoReplyDelayMinutes = prefs[INBOX_AUTO_REPLY_DELAY_KEY]
                    ?: InboxSettings.DEFAULT_AUTO_REPLY_DELAY_MINUTES,
                autoReplyTemplate = prefs[INBOX_AUTO_REPLY_TEMPLATE_KEY]
                    ?: InboxSettings.DEFAULT_AUTO_REPLY_TEMPLATE,
                silencedConversations = (prefs[INBOX_SILENCED_CONVERSATIONS_KEY] ?: emptySet())
                    .toSet(),
                silencedSince = SilencedChats.decode(prefs[INBOX_SILENCED_SINCE_KEY]),
                silencedApps = (prefs[INBOX_SILENCED_APPS_KEY] ?: emptySet()).toSet(),
                silencedTypes = (prefs[INBOX_SILENCED_TYPES_KEY] ?: emptySet()).toSet(),
                vipApps = (prefs[INBOX_VIP_APPS_KEY] ?: emptySet()).toSet(),
                vipConversations = (prefs[INBOX_VIP_CONVERSATIONS_KEY] ?: emptySet()).toSet(),
                vipTypes = (prefs[INBOX_VIP_TYPES_KEY] ?: emptySet()).toSet(),
                hideFilteredFromShade = prefs[INBOX_HIDE_FILTERED_FROM_SHADE_KEY] ?: true,
                clearCapturedFromShade = prefs[INBOX_CLEAR_CAPTURED_FROM_SHADE_KEY] ?: true,
                bubbleAlertLevel = BubbleAlertLevel.normalize(
                    prefs[INBOX_BUBBLE_ALERT_LEVEL_KEY]
                ),
                // Missing key means OFF: T7b changes another app's settings and
                // needs the advanced phone access, so it is opt-in.
                quietAlertsEnabled = prefs[INBOX_QUIET_ALERTS_ENABLED_KEY] ?: false,
                onDeviceOfflineAiEnabled = prefs[INBOX_ON_DEVICE_OFFLINE_AI_ENABLED_KEY] ?: true,
                onDeviceAiModelId = prefs[INBOX_ON_DEVICE_AI_MODEL_ID_KEY]
                    ?: InboxSettings.DEFAULT_ON_DEVICE_AI_MODEL_ID,
                androidAutoAlertsEnabled = prefs[INBOX_ANDROID_AUTO_ALERTS_ENABLED_KEY] ?: true,
                androidAutoAssistantCardEnabled = prefs[INBOX_ANDROID_AUTO_ASSISTANT_CARD_ENABLED_KEY] ?: true,
                waterDropNotificationsEnabled = prefs[INBOX_WATER_DROP_NOTIFICATIONS_ENABLED_KEY] ?: true,
            )
        }

    // Finance ledger (finance ledger S6): missing means OFF, because reading
    // bank notifications reveals salary and spending. No key means every
    // allowlisted app is on while the master switch is on.
    override val financeSettings: Flow<FinanceSettings> =
        dataStore.data.map { prefs ->
            FinanceSettings(
                enabled = prefs[FINANCE_FROM_NOTIFICATIONS_ENABLED_KEY] ?: false,
                disabledApps = (prefs[FINANCE_DISABLED_APPS_KEY] ?: emptySet()).toSet(),
            )
        }

    override suspend fun setThemeMode(mode: ThemeMode) {
        dataStore.edit { prefs -> prefs[THEME_MODE_KEY] = mode.name }
    }

    override suspend fun setThemePreset(preset: ThemePreset) {
        dataStore.edit { prefs -> prefs[THEME_PRESET_KEY] = preset.name }
    }

    override suspend fun setCustomColors(colors: ThemeColors) {
        dataStore.edit { prefs ->
            prefs[THEME_CUSTOM_ACCENT_KEY] = colors.accentArgb
            prefs[THEME_CUSTOM_BACKGROUND_KEY] = colors.backgroundArgb
            prefs[THEME_CUSTOM_CARD_KEY] = colors.cardArgb
            prefs[THEME_CUSTOM_TEXT_KEY] = colors.textArgb
        }
    }

    override suspend fun setThemeSettings(settings: ThemeSettings) {
        dataStore.edit { prefs ->
            prefs[THEME_MODE_KEY] = settings.mode.name
            prefs[THEME_PRESET_KEY] = settings.preset.name
            prefs[THEME_CUSTOM_ACCENT_KEY] = settings.custom.accentArgb
            prefs[THEME_CUSTOM_BACKGROUND_KEY] = settings.custom.backgroundArgb
            prefs[THEME_CUSTOM_CARD_KEY] = settings.custom.cardArgb
            prefs[THEME_CUSTOM_TEXT_KEY] = settings.custom.textArgb
        }
    }

    override suspend fun setInboxFollowedApps(apps: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_FOLLOWED_APPS_KEY] = apps }
    }

    override suspend fun setInboxReminderIntervalMinutes(minutes: Int) {
        // A zero-minute interval would mean "remind in a loop"; the reader
        // would have no sane fallback, so clamp at the writer.
        dataStore.edit { prefs -> prefs[INBOX_REMINDER_INTERVAL_KEY] = minutes.coerceAtLeast(1) }
    }

    override suspend fun setInboxRemindMinImportance(importance: String) {
        dataStore.edit { prefs ->
            prefs[INBOX_REMIND_MIN_IMPORTANCE_KEY] = InboxSettings.normalizeImportance(importance)
        }
    }

    override suspend fun setInboxAutoReplyEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_AUTO_REPLY_ENABLED_KEY] = enabled }
    }

    override suspend fun setInboxAutoReplyDelayMinutes(minutes: Int) {
        dataStore.edit { prefs -> prefs[INBOX_AUTO_REPLY_DELAY_KEY] = minutes.coerceAtLeast(0) }
    }

    override suspend fun setInboxAutoReplyTemplate(template: String) {
        dataStore.edit { prefs -> prefs[INBOX_AUTO_REPLY_TEMPLATE_KEY] = template }
    }

    override suspend fun setInboxSilencedConversations(conversations: Set<String>) {
        dataStore.edit { prefs ->
            val since = SilencedChats.sinceFor(
                conversations,
                SilencedChats.decode(prefs[INBOX_SILENCED_SINCE_KEY]),
                System.currentTimeMillis(),
            )
            prefs[INBOX_SILENCED_CONVERSATIONS_KEY] = conversations
            prefs[INBOX_SILENCED_SINCE_KEY] = SilencedChats.encode(since)
        }
    }

    override suspend fun setInboxSilencedApps(apps: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_SILENCED_APPS_KEY] = apps }
    }

    override suspend fun setInboxSilencedTypes(types: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_SILENCED_TYPES_KEY] = types }
    }

    override suspend fun setInboxVipApps(apps: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_VIP_APPS_KEY] = apps }
    }

    override suspend fun setInboxVipConversations(conversations: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_VIP_CONVERSATIONS_KEY] = conversations }
    }

    override suspend fun setInboxVipTypes(types: Set<String>) {
        dataStore.edit { prefs -> prefs[INBOX_VIP_TYPES_KEY] = types }
    }

    override suspend fun setFinanceFromNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[FINANCE_FROM_NOTIFICATIONS_ENABLED_KEY] = enabled }
    }

    override suspend fun setFinanceAppEnabled(appId: String, enabled: Boolean) {
        dataStore.edit { prefs ->
            val disabled = (prefs[FINANCE_DISABLED_APPS_KEY] ?: emptySet()).toMutableSet()
            if (enabled) disabled.remove(appId) else disabled.add(appId)
            prefs[FINANCE_DISABLED_APPS_KEY] = disabled
        }
    }

    override suspend fun setInboxHideFilteredFromShade(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_HIDE_FILTERED_FROM_SHADE_KEY] = enabled }
    }

    /**
     * Fills the timestamp for entries written by a build that stored only the
     * key set. Called once from [SettingsProvider]; preserves known dates.
     */
    suspend fun migrateSilencedSince(nowMillis: Long = System.currentTimeMillis()) {
        dataStore.edit { prefs ->
            val keys = prefs[INBOX_SILENCED_CONVERSATIONS_KEY] ?: return@edit
            val stored = SilencedChats.decode(prefs[INBOX_SILENCED_SINCE_KEY])
            if (keys.all { (stored[it] ?: 0L) > 0L }) return@edit
            prefs[INBOX_SILENCED_SINCE_KEY] = SilencedChats.encode(
                SilencedChats.sinceFor(keys, stored, nowMillis)
            )
        }
    }

    override suspend fun setInboxClearCapturedFromShade(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_CLEAR_CAPTURED_FROM_SHADE_KEY] = enabled }
    }

    override suspend fun setInboxBubbleAlertLevel(level: String) {
        dataStore.edit { prefs ->
            prefs[INBOX_BUBBLE_ALERT_LEVEL_KEY] = BubbleAlertLevel.normalize(level)
        }
    }

    override suspend fun setInboxQuietAlertsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_QUIET_ALERTS_ENABLED_KEY] = enabled }
    }

    override suspend fun setInboxOnDeviceOfflineAiEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_ON_DEVICE_OFFLINE_AI_ENABLED_KEY] = enabled }
    }

    override suspend fun setInboxOnDeviceAiModelId(modelId: String) {
        dataStore.edit { prefs -> prefs[INBOX_ON_DEVICE_AI_MODEL_ID_KEY] = modelId }
    }

    override suspend fun setAndroidAutoAlertsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_ANDROID_AUTO_ALERTS_ENABLED_KEY] = enabled }
    }

    override suspend fun setAndroidAutoAssistantCardEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_ANDROID_AUTO_ASSISTANT_CARD_ENABLED_KEY] = enabled }
    }

    override suspend fun setInboxWaterDropNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[INBOX_WATER_DROP_NOTIFICATIONS_ENABLED_KEY] = enabled }
    }

    // Missing key means ON: status reporting is opt-out, so an upgraded install
    // starts reporting without the owner having to touch anything.
    override val phoneStatusEnabled: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[PHONE_STATUS_ENABLED_KEY] ?: true }

    override suspend fun setPhoneStatusEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[PHONE_STATUS_ENABLED_KEY] = enabled }
    }

    // Missing key means OFF: command execution is opt-in twice (system grant
    // plus this switch), so a fresh or upgraded install never executes a tap.
    override val phoneControlEnabled: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[PHONE_CONTROL_ENABLED_KEY] ?: false }

    override suspend fun setPhoneControlEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[PHONE_CONTROL_ENABLED_KEY] = enabled }
    }

    // Missing key means OFF: the bubble draws over other apps, so it is opt-in
    // like command execution. The service also requires phone control, but the
    // two switches are stored separately so the owner can prepare the bubble
    // before turning control on.
    override val phoneBubbleEnabled: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[PHONE_BUBBLE_ENABLED_KEY] ?: false }

    override suspend fun setPhoneBubbleEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[PHONE_BUBBLE_ENABLED_KEY] = enabled }
    }

    // Missing key means ON: sharing the agenda is opt-out, like the phone
    // status report. Without READ_CALENDAR the reporter still sends nothing.
    override val calendarShareEnabled: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[CALENDAR_SHARE_ENABLED_KEY] ?: true }

    override suspend fun setCalendarShareEnabled(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[CALENDAR_SHARE_ENABLED_KEY] = enabled }
    }

    override val calendarLastUsedId: Flow<String> =
        dataStore.data.map { prefs -> prefs[CALENDAR_LAST_USED_ID_KEY].orEmpty() }

    override suspend fun setCalendarLastUsedId(calendarId: String) {
        dataStore.edit { prefs -> prefs[CALENDAR_LAST_USED_ID_KEY] = calendarId }
    }

    // Missing key means month: the Agenda opens as a calendar by default, and
    // the last choice is stored so switching tabs survives a restart.
    override val calendarViewMode: Flow<String> =
        dataStore.data.map { prefs -> prefs[CALENDAR_VIEW_MODE_KEY] ?: DEFAULT_VIEW_MODE }

    override suspend fun setCalendarViewMode(mode: String) {
        dataStore.edit { prefs -> prefs[CALENDAR_VIEW_MODE_KEY] = mode }
    }

    // polish-round T4: mirror of the PC's Agenda auto mode switch. Missing key
    // means OFF, the same default the server stores.
    override val calendarAutoAccept: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[CALENDAR_AUTO_ACCEPT_KEY] ?: false }

    override suspend fun setCalendarAutoAccept(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[CALENDAR_AUTO_ACCEPT_KEY] = enabled }
    }

    // Missing key means empty: before this feature there was no remembered
    // agent, and a blank record makes the picker fall back to the first
    // detected agent instead of preselecting nothing.
    override val terminalAgentPreferences: Flow<TerminalAgentPreferences> =
        dataStore.data.map { prefs ->
            TerminalAgentPreferences.decode(prefs[TERMINAL_AGENT_PREFERENCES_KEY])
        }

    override suspend fun setTerminalAgentPreferences(preferences: TerminalAgentPreferences) {
        dataStore.edit { prefs ->
            prefs[TERMINAL_AGENT_PREFERENCES_KEY] =
                TerminalAgentPreferences.encode(preferences)
        }
    }

    override val appSettingsCache: Flow<String> =
        dataStore.data.map { prefs -> prefs[APP_SETTINGS_CACHE_KEY].orEmpty() }

    override suspend fun setAppSettingsCache(raw: String) {
        dataStore.edit { prefs -> prefs[APP_SETTINGS_CACHE_KEY] = raw }
    }

    override val appSettingsSeeded: Flow<Boolean> =
        dataStore.data.map { prefs -> prefs[APP_SETTINGS_SEEDED_KEY] ?: false }

    override suspend fun setAppSettingsSeeded() {
        dataStore.edit { prefs -> prefs[APP_SETTINGS_SEEDED_KEY] = true }
    }

    private inline fun <reified T : Enum<T>> enumValue(raw: String?, fallback: T): T =
        raw?.let { stored -> enumValues<T>().firstOrNull { it.name == stored } } ?: fallback

    companion object {
        val THEME_MODE_KEY: Preferences.Key<String> = stringPreferencesKey("theme_mode")
        val THEME_PRESET_KEY: Preferences.Key<String> = stringPreferencesKey("theme_preset")
        val THEME_CUSTOM_ACCENT_KEY: Preferences.Key<Int> = intPreferencesKey("theme_custom_accent")
        val THEME_CUSTOM_BACKGROUND_KEY: Preferences.Key<Int> =
            intPreferencesKey("theme_custom_background")
        val THEME_CUSTOM_CARD_KEY: Preferences.Key<Int> = intPreferencesKey("theme_custom_card")
        val THEME_CUSTOM_TEXT_KEY: Preferences.Key<Int> = intPreferencesKey("theme_custom_text")

        /**
         * Followed app ids: a preset id or any package name. The preference
         * name keeps its original "enabled apps" spelling so a set already
         * stored by an older build is read without a migration.
         */
        val INBOX_FOLLOWED_APPS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_enabled_apps")
        val INBOX_REMINDER_INTERVAL_KEY: Preferences.Key<Int> =
            intPreferencesKey("inbox_reminder_interval_minutes")
        val INBOX_REMIND_MIN_IMPORTANCE_KEY: Preferences.Key<String> =
            stringPreferencesKey("inbox_remind_min_importance")
        val INBOX_AUTO_REPLY_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_auto_reply_enabled")
        val INBOX_AUTO_REPLY_DELAY_KEY: Preferences.Key<Int> =
            intPreferencesKey("inbox_auto_reply_delay_minutes")
        val INBOX_AUTO_REPLY_TEMPLATE_KEY: Preferences.Key<String> =
            stringPreferencesKey("inbox_auto_reply_template")

        /**
         * inbox-management T4: conversations silenced inside IDUPI, stored as
         * `app|conversation` keys. Missing means none, so an upgraded install
         * starts with nothing silenced.
         */
        val INBOX_SILENCED_CONVERSATIONS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_silenced_conversations")

        /** polish round T1: JSON map of conversation key -> silenced-at millis. */
        val INBOX_SILENCED_SINCE_KEY: Preferences.Key<String> =
            stringPreferencesKey("inbox_silenced_since")

        /** B3: apps silenced inside IDUPI (preset ids or package names). */
        val INBOX_SILENCED_APPS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_silenced_apps")

        /** B3: notification types silenced inside IDUPI (promotion, social_group, other). */
        val INBOX_SILENCED_TYPES_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_silenced_types")

        /** B5: VIP apps. Missing means none. */
        val INBOX_VIP_APPS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_vip_apps")

        /** B5: VIP conversations stored as `app|conversation`. */
        val INBOX_VIP_CONVERSATIONS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_vip_conversations")

        /** B5: VIP notification types. */
        val INBOX_VIP_TYPES_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("inbox_vip_types")

        /** Finance ledger (S6): read bank notifications into the ledger; default OFF. */
        val FINANCE_FROM_NOTIFICATIONS_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("finance_from_notifications_enabled")

        /** Finance ledger (S6): FinanceApp ids the owner switched off individually. */
        val FINANCE_DISABLED_APPS_KEY: Preferences.Key<Set<String>> =
            stringSetPreferencesKey("finance_disabled_apps")

        /**
         * B1: keep filtered captures out of the shade. Missing means ON, the
         * feature's agreed default.
         */
        val INBOX_HIDE_FILTERED_FROM_SHADE_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_hide_filtered_from_shade")

        /**
         * alerts-flow A1: clear captured notifications from the shade once the
         * PC accepted them. Missing means ON, the feature's agreed default.
         */
        val INBOX_CLEAR_CAPTURED_FROM_SHADE_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_clear_captured_from_shade")

        /**
         * notification-flow T5: bubble alert level, stored next to the phone
         * bubble switch. Missing means the agreed default (medium + high +
         * messages with a ready reply).
         */
        val INBOX_BUBBLE_ALERT_LEVEL_KEY: Preferences.Key<String> =
            stringPreferencesKey("inbox_bubble_alert_level")

        /** notification-flow T7b "Avisos solo de IDUPI"; missing means OFF. */
        val INBOX_QUIET_ALERTS_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_quiet_alerts_enabled")

        /** Phase 2 on-device offline AI summaries; missing means ON. */
        val INBOX_ON_DEVICE_OFFLINE_AI_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_on_device_offline_ai_enabled")

        /** Phase 2 selected local LiteRT-LM model preset id. */
        val INBOX_ON_DEVICE_AI_MODEL_ID_KEY: Preferences.Key<String> =
            stringPreferencesKey("inbox_on_device_ai_model_id")

        /** Phase 3: Android Auto voice alerts mirroring while connected to car; default ON. */
        val INBOX_ANDROID_AUTO_ALERTS_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_android_auto_alerts_enabled")

        /** Phase 3: Android Auto quick assistant voice card on connect; default ON. */
        val INBOX_ANDROID_AUTO_ASSISTANT_CARD_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_android_auto_assistant_card_enabled")

        /** R10d: water-drop sound for IDUPI notifications; default ON. */
        val INBOX_WATER_DROP_NOTIFICATIONS_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("inbox_water_drop_notifications_enabled")

        /** phone-agent T2: periodic status reporting to the PC; default ON. */
        val PHONE_STATUS_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("phone_status_enabled")

        /** phone-agent T3: execute PC commands through accessibility; default OFF. */
        val PHONE_CONTROL_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("phone_control_enabled")

        /** phone-bubble T4: draw the IDUPI bubble over other apps; default OFF. */
        val PHONE_BUBBLE_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("phone_bubble_enabled")

        /** phone-calendar T2: share the agenda with the PC; default ON. */
        val CALENDAR_SHARE_ENABLED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("calendar_share_enabled")

        /** phone-calendar T3: last calendar chosen in the add-event sheet. */
        val CALENDAR_LAST_USED_ID_KEY: Preferences.Key<String> =
            stringPreferencesKey("calendar_last_used_id")

        /** phone-calendar T5: last Agenda view mode (list, week or month). */
        val CALENDAR_VIEW_MODE_KEY: Preferences.Key<String> =
            stringPreferencesKey("calendar_view_mode")

        /** polish-round T4: Agenda auto mode mirror; default OFF. */
        val CALENDAR_AUTO_ACCEPT_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("calendar_auto_accept")

        /**
         * G1: remembered agent for project terminals, a single JSON string so
         * the default and the per-project map travel together. Missing means
         * the empty record.
         */
        val TERMINAL_AGENT_PREFERENCES_KEY: Preferences.Key<String> =
            stringPreferencesKey("terminal_agent_preferences")

        /** P3: last server `/api/v1/app-settings` body; empty until first sync. */
        val APP_SETTINGS_CACHE_KEY: Preferences.Key<String> =
            stringPreferencesKey("app_settings_cache")

        /**
         * R11: the phone seeded the server with its local theme/agent choices.
         * Missing means never seeded; the seeding rule itself reads the server
         * revision, so this key is a record, not the safety gate.
         */
        val APP_SETTINGS_SEEDED_KEY: Preferences.Key<Boolean> =
            booleanPreferencesKey("app_settings_seeded")

        private val DEFAULT_VIEW_MODE = CalendarViewMode.DEFAULT.storageValue
    }
}
