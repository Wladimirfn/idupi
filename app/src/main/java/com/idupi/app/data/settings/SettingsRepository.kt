package com.idupi.app.data.settings

import com.idupi.app.data.calendar.CalendarViewMode
import com.idupi.app.domain.model.BubbleAlertLevel
import com.idupi.app.domain.model.FinanceSettings
import com.idupi.app.domain.model.InboxSettings
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.model.ThemeSettings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Persisted app settings: the theme choices and the phone-side Alertas
 * configuration (phone-inbox T2).
 *
 * Production uses [DataStoreSettingsRepository] (crash-safe, survives app
 * restarts); tests and ViewModels without an injected repository use
 * [InMemorySettingsRepository].
 */
interface SettingsRepository {

    /** Observed theme choice; defaults to dark with the indigo accent. */
    val themeSettings: Flow<ThemeSettings>

    /** Observed Alertas capture/reminder/auto-reply configuration. */
    val inboxSettings: Flow<InboxSettings>

    /**
     * Observed finance-ledger choices (finance ledger S6). Missing values mean
     * OFF: reading bank notifications is sensitive, so the owner opts in.
     */
    val financeSettings: Flow<FinanceSettings>

    /**
     * Observed "send the phone status to the PC" switch (phone-agent T2).
     * Missing value means ON: status reporting is opt-out.
     */
    val phoneStatusEnabled: Flow<Boolean>

    /**
     * Observed "control from the PC" master switch (phone-agent T3). Missing
     * value means OFF: execution needs both this switch and the system
     * accessibility grant.
     */
    val phoneControlEnabled: Flow<Boolean>

    /**
     * Observed "Burbuja de IDUPI" switch (phone-bubble T4). Missing value means
     * OFF: the bubble draws over other apps, so the owner opts in explicitly.
     */
    val phoneBubbleEnabled: Flow<Boolean>

    /**
     * Observed "share my agenda with the PC" switch (phone-calendar T2).
     * Missing value means ON: reporting starts as soon as the calendar
     * permission is granted, matching the status-reporting default.
     */
    val calendarShareEnabled: Flow<Boolean>

    /** Last calendar the owner saved an event in; empty when none. */
    val calendarLastUsedId: Flow<String>

    /**
     * Observed Agenda view mode (phone-calendar T5): `list`, `week` or `month`.
     * Missing value means `month`, the calendar-like default.
     */
    val calendarViewMode: Flow<String>

    /**
     * Agenda auto mode mirror (polish-round T4). The PC owns the switch; this
     * cached value keeps the Agenda toggle usable offline. Missing means OFF.
     */
    val calendarAutoAccept: Flow<Boolean>

    /**
     * Remembered agent for project terminals (G1): the global default and the
     * per-project overrides. Missing means empty, so a fresh install preselects
     * the first detected agent.
     */
    val terminalAgentPreferences: Flow<TerminalAgentPreferences>

    /**
     * Raw JSON of the last `/api/v1/app-settings` body (P3). Empty when the
     * phone never reached the server. The sync layer reads it to keep the agent
     * options and the last revision available offline; the theme itself lives
     * in the typed keys above so the UI keeps working without parsing JSON.
     */
    val appSettingsCache: Flow<String>

    /**
     * True once the phone seeded the server with its own theme/agent choices
     * (R11). This is a record for support and tests, not the safety gate: the
     * seeding decision itself is stateless (a server at revision 0 has never
     * been written by a client), so a later server wipe is still protected
     * even if this flag is already set.
     */
    val appSettingsSeeded: Flow<Boolean>

    /** Marks that the phone seeded the server (R11, first settings sync). */
    suspend fun setAppSettingsSeeded()

    suspend fun setThemeMode(mode: ThemeMode)

    suspend fun setThemePreset(preset: ThemePreset)

    suspend fun setCustomColors(colors: ThemeColors)

    /** Writes the three theme keys in one transaction (theme sync apply). */
    suspend fun setThemeSettings(settings: ThemeSettings)

    /**
     * [apps] are followed app ids: a [com.idupi.app.domain.model.InboxApp.id]
     * or the package name of any other app.
     */
    suspend fun setInboxFollowedApps(apps: Set<String>)

    suspend fun setInboxReminderIntervalMinutes(minutes: Int)

    /** `high` or `medium`; anything else reads back as `high`. */
    suspend fun setInboxRemindMinImportance(importance: String)

    suspend fun setInboxAutoReplyEnabled(enabled: Boolean)

    suspend fun setInboxAutoReplyDelayMinutes(minutes: Int)

    suspend fun setInboxAutoReplyTemplate(template: String)

    /**
     * Conversations silenced inside IDUPI, keyed by
     * [com.idupi.app.data.inbox.inboxConversationKey].
     */
    suspend fun setInboxSilencedConversations(conversations: Set<String>)

    /** B3: apps silenced inside IDUPI (preset ids or package names). */
    suspend fun setInboxSilencedApps(apps: Set<String>)

    /** B3: [com.idupi.app.data.inbox.InboxNotificationType] values silenced inside IDUPI. */
    suspend fun setInboxSilencedTypes(types: Set<String>)

    /** B5: VIP apps that always alert. */
    suspend fun setInboxVipApps(apps: Set<String>)

    /** B5: VIP conversations that always alert. */
    suspend fun setInboxVipConversations(conversations: Set<String>)

    /** B5: VIP notification types that always alert. */
    suspend fun setInboxVipTypes(types: Set<String>)

    /** "Finanzas desde notificaciones": default OFF. */
    suspend fun setFinanceFromNotificationsEnabled(enabled: Boolean)

    /** Per-finance-app switch, keyed by `FinanceApp.id`; enabled removes it. */
    suspend fun setFinanceAppEnabled(appId: String, enabled: Boolean)

    /** B1: "Ocultar de la barra lo que IDUPI filtra"; missing means ON. */
    suspend fun setInboxHideFilteredFromShade(enabled: Boolean)

    /**
     * "Remove what IDUPI already captured from the shade" (alerts-flow A1).
     * Missing value means ON.
     */
    suspend fun setInboxClearCapturedFromShade(enabled: Boolean)

    /** notification-flow T5: [BubbleAlertLevel] wire value. */
    suspend fun setInboxBubbleAlertLevel(level: String)

    /** notification-flow T7b: "Avisos solo de IDUPI"; missing value means OFF. */
    suspend fun setInboxQuietAlertsEnabled(enabled: Boolean)

    /** Phase 2: on-device offline alert summarization on capable phones; default ON. */
    suspend fun setInboxOnDeviceOfflineAiEnabled(enabled: Boolean)

    /** Phase 2: selected local LiteRT-LM preset (`qwen25_15b` quality vs `qwen3_06b` fast). */
    suspend fun setInboxOnDeviceAiModelId(modelId: String)

    /** Phase 3: mirror alerts as Android Auto voice-reply cards while driving; default ON. */
    suspend fun setAndroidAutoAlertsEnabled(enabled: Boolean)

    /** Phase 3: show quick "IDUPI Asistente" voice card when connected to Android Auto; default ON. */
    suspend fun setAndroidAutoAssistantCardEnabled(enabled: Boolean)

    /** R10d: water-drop sound for IDUPI notifications; default ON. */
    suspend fun setInboxWaterDropNotificationsEnabled(enabled: Boolean)

    suspend fun setPhoneStatusEnabled(enabled: Boolean)

    suspend fun setPhoneControlEnabled(enabled: Boolean)

    suspend fun setPhoneBubbleEnabled(enabled: Boolean)

    suspend fun setCalendarShareEnabled(enabled: Boolean)

    suspend fun setCalendarLastUsedId(calendarId: String)

    suspend fun setCalendarViewMode(mode: String)

    suspend fun setCalendarAutoAccept(enabled: Boolean)

    /** G1: stores the whole remembered-agent record (default + overrides). */
    suspend fun setTerminalAgentPreferences(preferences: TerminalAgentPreferences)

    /** P3: caches the last server body so options survive an offline launch. */
    suspend fun setAppSettingsCache(raw: String)
}

/** In-memory [SettingsRepository] backed by [MutableStateFlow]s. */
class InMemorySettingsRepository(
    initial: ThemeSettings = ThemeSettings(),
    initialInbox: InboxSettings = InboxSettings(),
    initialFinance: FinanceSettings = FinanceSettings(),
    initialPhoneStatusEnabled: Boolean = true,
    initialPhoneControlEnabled: Boolean = false,
    initialPhoneBubbleEnabled: Boolean = false,
    initialCalendarShareEnabled: Boolean = true,
    initialCalendarLastUsedId: String = "",
    initialCalendarViewMode: String = CalendarViewMode.DEFAULT.storageValue,
    initialCalendarAutoAccept: Boolean = false,
    initialTerminalAgentPreferences: TerminalAgentPreferences = TerminalAgentPreferences(),
    initialAppSettingsCache: String = "",
    initialAppSettingsSeeded: Boolean = false,
) : SettingsRepository {

    private val _themeSettings = MutableStateFlow(initial)
    private val _inboxSettings = MutableStateFlow(initialInbox)
    private val _financeSettings = MutableStateFlow(initialFinance)
    private val _phoneStatusEnabled = MutableStateFlow(initialPhoneStatusEnabled)
    private val _phoneControlEnabled = MutableStateFlow(initialPhoneControlEnabled)
    private val _phoneBubbleEnabled = MutableStateFlow(initialPhoneBubbleEnabled)
    private val _calendarShareEnabled = MutableStateFlow(initialCalendarShareEnabled)
    private val _calendarLastUsedId = MutableStateFlow(initialCalendarLastUsedId)
    private val _calendarViewMode = MutableStateFlow(initialCalendarViewMode)
    private val _calendarAutoAccept = MutableStateFlow(initialCalendarAutoAccept)
    private val _terminalAgentPreferences = MutableStateFlow(initialTerminalAgentPreferences)
    private val _appSettingsCache = MutableStateFlow(initialAppSettingsCache)
    private val _appSettingsSeeded = MutableStateFlow(initialAppSettingsSeeded)

    override val themeSettings: Flow<ThemeSettings> = _themeSettings.asStateFlow()

    override val inboxSettings: Flow<InboxSettings> = _inboxSettings.asStateFlow()

    override val financeSettings: Flow<FinanceSettings> = _financeSettings.asStateFlow()

    override val phoneStatusEnabled: Flow<Boolean> = _phoneStatusEnabled.asStateFlow()

    override val phoneControlEnabled: Flow<Boolean> = _phoneControlEnabled.asStateFlow()

    override val phoneBubbleEnabled: Flow<Boolean> = _phoneBubbleEnabled.asStateFlow()

    override val calendarShareEnabled: Flow<Boolean> = _calendarShareEnabled.asStateFlow()

    override val calendarLastUsedId: Flow<String> = _calendarLastUsedId.asStateFlow()

    override val calendarViewMode: Flow<String> = _calendarViewMode.asStateFlow()

    override val calendarAutoAccept: Flow<Boolean> = _calendarAutoAccept.asStateFlow()

    override val terminalAgentPreferences: Flow<TerminalAgentPreferences> =
        _terminalAgentPreferences.asStateFlow()

    override val appSettingsCache: Flow<String> = _appSettingsCache.asStateFlow()

    override val appSettingsSeeded: Flow<Boolean> = _appSettingsSeeded.asStateFlow()

    override suspend fun setThemeMode(mode: ThemeMode) {
        _themeSettings.update { it.copy(mode = mode) }
    }

    override suspend fun setThemePreset(preset: ThemePreset) {
        _themeSettings.update { it.copy(preset = preset) }
    }

    override suspend fun setCustomColors(colors: ThemeColors) {
        _themeSettings.update { it.copy(custom = colors) }
    }

    override suspend fun setThemeSettings(settings: ThemeSettings) {
        _themeSettings.value = settings
    }

    override suspend fun setInboxFollowedApps(apps: Set<String>) {
        _inboxSettings.update { it.copy(followedApps = apps.toSet()) }
    }

    override suspend fun setInboxReminderIntervalMinutes(minutes: Int) {
        _inboxSettings.update { it.copy(reminderIntervalMinutes = minutes.coerceAtLeast(1)) }
    }

    override suspend fun setInboxRemindMinImportance(importance: String) {
        _inboxSettings.update {
            it.copy(remindMinImportance = InboxSettings.normalizeImportance(importance))
        }
    }

    override suspend fun setInboxAutoReplyEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(autoReplyEnabled = enabled) }
    }

    override suspend fun setInboxAutoReplyDelayMinutes(minutes: Int) {
        _inboxSettings.update { it.copy(autoReplyDelayMinutes = minutes.coerceAtLeast(0)) }
    }

    override suspend fun setInboxAutoReplyTemplate(template: String) {
        _inboxSettings.update { it.copy(autoReplyTemplate = template) }
    }

    override suspend fun setInboxSilencedConversations(conversations: Set<String>) {
        _inboxSettings.update {
            it.copy(
                silencedConversations = conversations.toSet(),
                silencedSince = SilencedChats.sinceFor(
                    conversations,
                    it.silencedSince,
                    System.currentTimeMillis(),
                ),
            )
        }
    }

    override suspend fun setInboxClearCapturedFromShade(enabled: Boolean) {
        _inboxSettings.update { it.copy(clearCapturedFromShade = enabled) }
    }

    override suspend fun setInboxSilencedApps(apps: Set<String>) {
        _inboxSettings.update { it.copy(silencedApps = apps.toSet()) }
    }

    override suspend fun setInboxSilencedTypes(types: Set<String>) {
        _inboxSettings.update { it.copy(silencedTypes = types.toSet()) }
    }

    override suspend fun setInboxVipApps(apps: Set<String>) {
        _inboxSettings.update { it.copy(vipApps = apps.toSet()) }
    }

    override suspend fun setInboxVipConversations(conversations: Set<String>) {
        _inboxSettings.update { it.copy(vipConversations = conversations.toSet()) }
    }

    override suspend fun setInboxVipTypes(types: Set<String>) {
        _inboxSettings.update { it.copy(vipTypes = types.toSet()) }
    }

    override suspend fun setFinanceFromNotificationsEnabled(enabled: Boolean) {
        _financeSettings.update { it.copy(enabled = enabled) }
    }

    override suspend fun setFinanceAppEnabled(appId: String, enabled: Boolean) {
        _financeSettings.update {
            if (enabled) {
                it.copy(disabledApps = it.disabledApps - appId)
            } else {
                it.copy(disabledApps = it.disabledApps + appId)
            }
        }
    }

    override suspend fun setInboxHideFilteredFromShade(enabled: Boolean) {
        _inboxSettings.update { it.copy(hideFilteredFromShade = enabled) }
    }

    override suspend fun setInboxBubbleAlertLevel(level: String) {
        _inboxSettings.update { it.copy(bubbleAlertLevel = BubbleAlertLevel.normalize(level)) }
    }

    override suspend fun setInboxQuietAlertsEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(quietAlertsEnabled = enabled) }
    }

    override suspend fun setInboxOnDeviceOfflineAiEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(onDeviceOfflineAiEnabled = enabled) }
    }

    override suspend fun setInboxOnDeviceAiModelId(modelId: String) {
        _inboxSettings.update { it.copy(onDeviceAiModelId = modelId) }
    }

    override suspend fun setAndroidAutoAlertsEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(androidAutoAlertsEnabled = enabled) }
    }

    override suspend fun setAndroidAutoAssistantCardEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(androidAutoAssistantCardEnabled = enabled) }
    }

    override suspend fun setInboxWaterDropNotificationsEnabled(enabled: Boolean) {
        _inboxSettings.update { it.copy(waterDropNotificationsEnabled = enabled) }
    }

    override suspend fun setPhoneStatusEnabled(enabled: Boolean) {
        _phoneStatusEnabled.value = enabled
    }

    override suspend fun setPhoneControlEnabled(enabled: Boolean) {
        _phoneControlEnabled.value = enabled
    }

    override suspend fun setPhoneBubbleEnabled(enabled: Boolean) {
        _phoneBubbleEnabled.value = enabled
    }

    override suspend fun setCalendarShareEnabled(enabled: Boolean) {
        _calendarShareEnabled.value = enabled
    }

    override suspend fun setCalendarLastUsedId(calendarId: String) {
        _calendarLastUsedId.value = calendarId
    }

    override suspend fun setCalendarViewMode(mode: String) {
        _calendarViewMode.value = mode
    }

    override suspend fun setCalendarAutoAccept(enabled: Boolean) {
        _calendarAutoAccept.value = enabled
    }

    override suspend fun setTerminalAgentPreferences(preferences: TerminalAgentPreferences) {
        _terminalAgentPreferences.value = preferences
    }

    override suspend fun setAppSettingsCache(raw: String) {
        _appSettingsCache.value = raw
    }

    override suspend fun setAppSettingsSeeded() {
        _appSettingsSeeded.value = true
    }
}
