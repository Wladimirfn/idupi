package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.IduPiApp
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.car.CarConnectionKind
import com.idupi.app.data.car.CarConnectionMonitor
import com.idupi.app.data.inbox.AndroidInstalledApps
import com.idupi.app.data.inbox.InboxAlertHost
import com.idupi.app.data.inbox.InboxCaptureController
import com.idupi.app.data.inbox.InboxCaptureGateway
import com.idupi.app.data.inbox.InboxCaptureState
import com.idupi.app.data.inbox.InboxNotificationType
import com.idupi.app.data.inbox.InboxScanResult
import com.idupi.app.data.inbox.InboxSession
import com.idupi.app.data.inbox.InstalledAppInventory
import com.idupi.app.data.inbox.InstalledAppsSource
import com.idupi.app.data.inbox.ai.OnDeviceAiGateway
import com.idupi.app.data.inbox.ai.OnDeviceAiModelPreset
import com.idupi.app.data.inbox.ai.OnDeviceAiProvider
import com.idupi.app.data.inbox.ai.OnDeviceAiState
import com.idupi.app.data.inbox.chat.ChatTitleStore
import com.idupi.app.data.inbox.chat.RecentConversation
import com.idupi.app.data.inbox.chat.RecentConversations
import com.idupi.app.data.inbox.quiet.QuietChannelController
import com.idupi.app.data.inbox.quiet.QuietChannelManager
import com.idupi.app.data.inbox.quiet.QuietChannelState
import com.idupi.app.data.notification.IduPiWaterDropSound
import com.idupi.app.data.phone.shell.PhoneShellStage
import com.idupi.app.data.phone.shell.PhoneShellStatus
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.InboxSettings
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Agent/model/effort the PC uses to analyze inbox messages, plus the
 * screen's save/load feedback (phone-inbox T5).
 */
data class InboxAgentConfigState(
    val agent: String = DEFAULT_AGENT,
    val model: String = "",
    val effort: String = DEFAULT_EFFORT,
    /**
     * alerts-flow A4: lets the PC start work by itself for important alerts
     * (investigation of a technical failure, reply draft). Defaults on to
     * match the server's `DEFAULT_PROACTIVE`.
     */
    val proactive: Boolean = true,
    /**
     * notification-flow T5: how often the PC digests open groups. Mirrors the
     * server's `groupDigestMinutes` (default 30; 15/30/60/120 in the UI).
     */
    val groupDigestMinutes: Int = 30,
    val agents: List<String> = DEFAULT_AGENTS,
    val efforts: List<String> = DEFAULT_EFFORTS,
    /** Model ids cached from the server; only meaningful for opencode. */
    val models: List<String> = emptyList(),
    val isLoading: Boolean = false,
    val isLoadingModels: Boolean = false,
    val isSaving: Boolean = false,
    val errorMessage: String? = null,
    val successMessage: String? = null,
) {
    companion object {
        const val DEFAULT_AGENT = "opencode"
        const val DEFAULT_EFFORT = "max"

        /** Mirrors the server's supported agents; used until GET /config answers. */
        val DEFAULT_AGENTS = listOf("opencode", "claude", "codex", "pi")

        /** Mirrors `EFFORTS` in idupi-server/lib/inbox-agent.mjs. */
        val DEFAULT_EFFORTS = listOf("low", "medium", "high", "max")

        /** The only agent with a server-cached model catalog. */
        const val OPENCODE = "opencode"
    }
}

/**
 * State of the "Leer notificaciones ahora" action (inbox capture fix T1).
 * [scanMessage] is the short result under the button.
 */
data class InboxCaptureActionState(
    val isScanning: Boolean = false,
    val scanMessage: String? = null,
)

/**
 * Installed launchable apps offered in Ajustes > Alertas (phone-inbox T3).
 * [inventory] splits presets (top) from the rest of the phone; both groups are
 * already sorted by label.
 */
data class InstalledAppsState(
    val inventory: InstalledAppInventory = InstalledAppInventory(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
)

/**
 * Ajustes > Alertas (phone-inbox T5): listener access is a platform check the
 * screen owns, while everything else lives here.
 *
 * Phone-side capture/reminder/auto-reply choices are persisted through
 * [SettingsRepository] (DataStore in production, in-memory in tests); the
 * agent/model/effort lives on the PC and is read/saved through the client, so
 * it is loaded only when the section appears instead of at app start.
 *
 * Capture reliability (inbox capture fix T1): [captureStatus] mirrors the
 * process-wide listener diagnostics and [scanNow] asks the connected listener
 * to read the notifications already in the shade plus drain the retry queue.
 * The gateway is injected so both are tested with a fake.
 *
 * Followed apps (phone-inbox T3): [installedApps] is the launchable inventory,
 * loaded through an injected [InstalledAppsSource]; [setAppFollowed] persists
 * a preset id or a package name in the same DataStore key as before.
 */
class InboxSettingsViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
    private val settingsRepository: SettingsRepository = SettingsProvider.repository,
    private val captureGateway: InboxCaptureGateway = InboxCaptureController,
    private val installedAppsSource: InstalledAppsSource = AndroidInstalledApps,
    private val quietController: QuietChannelController = QuietChannelManager,
    /**
     * Recent conversations offered by "Agregar chat" (polish round T1). The
     * durable title store covers captures from past processes; the in-memory
     * session covers this one. Injected so the picker data is testable.
     */
    private val recentConversationSource: () -> List<RecentConversation> = {
        RecentConversations.merge(
            titles = ChatTitleStore(IduPiApp.instance).records(),
            session = InboxSession.all(),
        )
    },
    private val onDeviceAi: OnDeviceAiGateway? = OnDeviceAiProvider.getOrNull(),
) : ViewModel() {

    private val client get() = clientSource.client

    val inboxSettings: StateFlow<InboxSettings> = settingsRepository.inboxSettings
        .stateIn(viewModelScope, SharingStarted.Eagerly, InboxSettings())

    /** T7b: whether the shell bridge can silence the source apps right now. */
    val quietState: StateFlow<QuietChannelState> = quietController.state

    /** Phase 2: on-device AICore / Gemini Nano NPU availability on this phone. */
    val onDeviceAiState: StateFlow<OnDeviceAiState> =
        onDeviceAi?.state ?: MutableStateFlow(OnDeviceAiState())

    /** Phase 3: live Android Auto projection / Automotive OS connection state. */
    val carConnectionKind: StateFlow<CarConnectionKind> = CarConnectionMonitor.connectionKind

    init {
        // T7b: when the advanced phone access finishes starting, retry whatever
        // the quiet mode could not do while the bridge was down.
        viewModelScope.launch {
            PhoneShellStatus.state.collect { state ->
                if (state.stage == PhoneShellStage.BRIDGE_ACTIVE) {
                    quietController.onBridgeReady()
                }
            }
        }
    }

    /** Live listener/upload/retry state owned by the capture layer. */
    val captureStatus: StateFlow<InboxCaptureState> = captureGateway.status

    private val _captureAction = MutableStateFlow(InboxCaptureActionState())
    val captureAction: StateFlow<InboxCaptureActionState> = _captureAction.asStateFlow()

    private val _agentConfig = MutableStateFlow(InboxAgentConfigState())
    val agentConfig: StateFlow<InboxAgentConfigState> = _agentConfig.asStateFlow()

    private val _installedApps = MutableStateFlow(InstalledAppsState())
    val installedApps: StateFlow<InstalledAppsState> = _installedApps.asStateFlow()

    private var configLoaded = false

    private var installedAppsLoaded = false

    /**
     * Reads the PC's current agent configuration. The section calls this from
     * a `LaunchedEffect`, so a repeated recomposition does not refetch; pass
     * [force] after a successful save or for an explicit reload.
     */
    fun loadConfig(force: Boolean = false) {
        if (_agentConfig.value.isLoading) return
        if (!force && configLoaded) return
        viewModelScope.launch {
            _agentConfig.update {
                it.copy(isLoading = true, errorMessage = null, successMessage = null)
            }
            try {
                val config = client.getInboxConfig()
                configLoaded = true
                _agentConfig.update { state ->
                    state.copy(
                        agent = config.agent.ifBlank { state.agent },
                        model = config.model,
                        effort = config.effort.ifBlank { state.effort },
                        proactive = config.proactive,
                        groupDigestMinutes = config.groupDigestMinutes,
                        agents = config.agents.ifEmpty { InboxAgentConfigState.DEFAULT_AGENTS },
                        efforts = config.efforts.ifEmpty { InboxAgentConfigState.DEFAULT_EFFORTS },
                        isLoading = false
                    )
                }
                loadModels(_agentConfig.value.agent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load inbox config", e)
                _agentConfig.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "No se pudo cargar la configuración: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun setAgent(agent: String) {
        _agentConfig.update { it.copy(agent = agent) }
        if (agent != InboxAgentConfigState.OPENCODE) {
            _agentConfig.update { it.copy(models = emptyList(), isLoadingModels = false) }
            return
        }
        loadModels(agent)
    }

    fun setModel(model: String) {
        _agentConfig.update { it.copy(model = model) }
    }

    fun setEffort(effort: String) {
        _agentConfig.update { it.copy(effort = effort) }
    }

    /**
     * alerts-flow A4: the owner turned "Alertas proactivas" on/off. It is
     * persisted with the same Save as agent/model/effort because it changes
     * what the PC runs on its own.
     */
    fun setProactive(enabled: Boolean) {
        _agentConfig.update { it.copy(proactive = enabled) }
    }

    /**
     * notification-flow T5: the group digest cadence is a server config, so it
     * saves on selection through the existing config route. The rest of the
     * analyst config is sent unchanged so the server's validation passes.
     */
    fun setGroupDigestMinutes(minutes: Int) {
        if (_agentConfig.value.isSaving) return
        val state = _agentConfig.value
        if (state.model.isBlank()) {
            _agentConfig.update {
                it.copy(errorMessage = "Carga la configuración del analista primero")
            }
            return
        }
        viewModelScope.launch {
            _agentConfig.update {
                it.copy(isSaving = true, errorMessage = null, successMessage = null)
            }
            try {
                val config = client.updateInboxConfig(
                    state.agent,
                    state.model,
                    state.effort,
                    state.proactive,
                    minutes
                )
                _agentConfig.update {
                    it.copy(
                        groupDigestMinutes = config.groupDigestMinutes,
                        isSaving = false,
                        successMessage = "Frecuencia de resumen guardada"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save the group digest interval", e)
                _agentConfig.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = "No se pudo guardar la frecuencia: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    fun clearFeedback() {
        _agentConfig.update { it.copy(errorMessage = null, successMessage = null) }
    }

    // --- Capture reliability (inbox capture fix T1) ---

    /** Refreshes the pending retry count shown in Ajustes. */
    fun refreshCaptureStatus() {
        viewModelScope.launch {
            try {
                captureGateway.refreshPendingCount()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Could not refresh inbox capture status", e)
            }
        }
    }

    /**
     * Asks the connected listener to read the shade and retry queued uploads.
     * [InboxCaptureActionState.scanMessage] is the short result the owner sees.
     */
    fun scanNow() {
        if (_captureAction.value.isScanning) return
        _captureAction.update { it.copy(isScanning = true, scanMessage = null) }
        viewModelScope.launch {
            val message = try {
                when (val result = captureGateway.scanNow()) {
                    is InboxScanResult.Completed -> scanResultMessage(result.sent)
                    InboxScanResult.NotConnected -> "Lector no conectado"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Inbox capture scan failed", e)
                "No se pudo leer las notificaciones"
            }
            _captureAction.update { it.copy(isScanning = false, scanMessage = message) }
        }
    }

    private fun scanResultMessage(sent: Int): String =
        if (sent == 1) "1 notificación enviada" else "$sent notificaciones enviadas"

    fun saveConfig() {
        val state = _agentConfig.value
        if (state.isSaving) return

        val agent = state.agent.trim()
        val model = state.model.trim()
        val effort = state.effort.trim()
        if (agent.isEmpty() || model.isEmpty() || effort.isEmpty()) {
            _agentConfig.update {
                it.copy(
                    errorMessage = "Completa agente, modelo y esfuerzo",
                    successMessage = null
                )
            }
            return
        }

        viewModelScope.launch {
            _agentConfig.update {
                it.copy(isSaving = true, errorMessage = null, successMessage = null)
            }
            try {
                val config = client.updateInboxConfig(
                    agent,
                    model,
                    effort,
                    state.proactive,
                    state.groupDigestMinutes
                )
                _agentConfig.update {
                    it.copy(
                        agent = config.agent.ifBlank { agent },
                        model = config.model.ifBlank { model },
                        effort = config.effort.ifBlank { effort },
                        proactive = config.proactive,
                        groupDigestMinutes = config.groupDigestMinutes,
                        agents = config.agents.ifEmpty { it.agents },
                        efforts = config.efforts.ifEmpty { it.efforts },
                        isSaving = false,
                        successMessage = "Configuración guardada"
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to save inbox config", e)
                _agentConfig.update {
                    it.copy(
                        isSaving = false,
                        errorMessage = "No se pudo guardar la configuración: ${e.localizedMessage}"
                    )
                }
            }
        }
    }

    // --- Phone-side settings, persisted immediately ---

    /**
     * Reads the phone's launchable apps for "Apps a seguir". The section calls
     * this from a `LaunchedEffect`, so a recomposition does not requery; pass
     * [force] after an install or for an explicit reload.
     */
    fun loadInstalledApps(force: Boolean = false) {
        if (_installedApps.value.isLoading) return
        if (!force && installedAppsLoaded) return
        viewModelScope.launch {
            _installedApps.update { it.copy(isLoading = true, errorMessage = null) }
            try {
                val inventory = installedAppsSource.load()
                installedAppsLoaded = true
                _installedApps.value = InstalledAppsState(inventory = inventory)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not list installed apps", e)
                _installedApps.update {
                    it.copy(
                        isLoading = false,
                        errorMessage = "No se pudieron leer las apps instaladas"
                    )
                }
            }
        }
    }

    fun setAppFollowed(appId: String, followed: Boolean) {
        viewModelScope.launch {
            // Read the latest stored set inside the coroutine: two quick
            // toggles must not both start from the same stale snapshot.
            val current = settingsRepository.inboxSettings.first().followedApps
            val updated = if (followed) current + appId else current - appId
            settingsRepository.setInboxFollowedApps(updated)
            // T7b: an app that stops being followed must get its channels back.
            quietController.onFollowedAppsChanged()
        }
    }

    /** Removes (or restores) one conversation from the silenced list. */
    fun setConversationSilenced(conversationKey: String, silenced: Boolean) {
        if (conversationKey.isBlank()) return
        viewModelScope.launch {
            val current = settingsRepository.inboxSettings.first().silencedConversations
            settingsRepository.setInboxSilencedConversations(
                if (silenced) current + conversationKey else current - conversationKey
            )
            if (silenced) {
                val settings = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxVipConversations(
                    settings.vipConversations - conversationKey
                )
            }
            // Same rule as the Alertas card: silencing also removes a row that
            // the bubble may already be showing.
            if (silenced) InboxAlertHost.removeConversation(conversationKey)
        }
    }

    /**
     * B1: "Ocultar de la barra lo que IDUPI filtra". The listener observes the
     * persisted value; no bridge call is needed.
     */
    fun setHideFilteredFromShade(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setInboxHideFilteredFromShade(enabled)
        }
    }

    /** B3: silence or unsilence one app (preset id or package name). */
    fun setAppSilenced(app: String, silenced: Boolean) {
        if (app.isBlank()) return
        viewModelScope.launch {
            try {
                val current = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxSilencedApps(
                    if (silenced) current.silencedApps + app else current.silencedApps - app
                )
                if (silenced) settingsRepository.setInboxVipApps(current.vipApps - app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update silenced apps", e)
            }
        }
    }

    /** B3: silence or unsilence one notification type. */
    fun setTypeSilenced(type: String, silenced: Boolean) {
        val normalized = InboxNotificationType.normalize(type)
        viewModelScope.launch {
            try {
                val current = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxSilencedTypes(
                    if (silenced) current.silencedTypes + normalized else current.silencedTypes - normalized
                )
                if (silenced) settingsRepository.setInboxVipTypes(current.vipTypes - normalized)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update silenced types", e)
            }
        }
    }

    /** B5: mark or unmark one app as important. */
    fun setAppVip(app: String, vip: Boolean) {
        if (app.isBlank()) return
        viewModelScope.launch {
            try {
                val current = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxVipApps(
                    if (vip) current.vipApps + app else current.vipApps - app
                )
                if (vip) settingsRepository.setInboxSilencedApps(current.silencedApps - app)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update VIP apps", e)
            }
        }
    }

    /** B5: mark or unmark one conversation as important. */
    fun setConversationVip(conversationKey: String, vip: Boolean) {
        if (conversationKey.isBlank()) return
        viewModelScope.launch {
            try {
                val current = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxVipConversations(
                    if (vip) current.vipConversations + conversationKey
                    else current.vipConversations - conversationKey
                )
                if (vip) {
                    settingsRepository.setInboxSilencedConversations(
                        current.silencedConversations - conversationKey
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update VIP conversations", e)
            }
        }
    }

    /** B5: mark or unmark one notification type as important. */
    fun setTypeVip(type: String, vip: Boolean) {
        val normalized = InboxNotificationType.normalize(type)
        viewModelScope.launch {
            try {
                val current = settingsRepository.inboxSettings.first()
                settingsRepository.setInboxVipTypes(
                    if (vip) current.vipTypes + normalized else current.vipTypes - normalized
                )
                if (vip) settingsRepository.setInboxSilencedTypes(current.silencedTypes - normalized)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not update VIP types", e)
            }
        }
    }

    /**
     * Conversations "Agregar chat" offers (polish round T1): app label and chat
     * title, newest first, including what this process captured. The screen
     * hides the ones already silenced.
     */
    fun recentConversations(): List<RecentConversation> = recentConversationSource()

    fun setReminderInterval(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.setInboxReminderIntervalMinutes(minutes)
        }
    }

    /**
     * alerts-flow A1: captured notifications leave the shade once the PC
     * accepted them. Turning this off keeps every capture visible.
     */
    fun setClearCapturedFromShade(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setInboxClearCapturedFromShade(enabled)
        }
    }

    fun setRemindMinImportance(importance: String) {
        viewModelScope.launch {
            settingsRepository.setInboxRemindMinImportance(importance)
        }
    }

    /** notification-flow T5: "Avisos en la burbuja" choice, persisted locally. */
    fun setBubbleAlertLevel(level: String) {
        viewModelScope.launch {
            settingsRepository.setInboxBubbleAlertLevel(level)
        }
    }

    /**
     * notification-flow T7b: "Avisos solo de IDUPI". Persist first (the
     * coordinator re-reads the setting), then let the bridge lower or restore
     * the followed apps' channels.
     */
    fun setQuietAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setInboxQuietAlertsEnabled(enabled)
            if (enabled) quietController.onEnabled() else quietController.onDisabled()
        }
    }

    /** Phase 2: toggle on-device offline summarization (only active on NPU/AICore phones). */
    fun setOnDeviceOfflineAiEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setInboxOnDeviceOfflineAiEnabled(enabled)
        }
    }

    fun refreshOnDeviceAiStatus() {
        val gateway = onDeviceAi ?: return
        viewModelScope.launch {
            gateway.refreshStatus()
        }
    }

    fun downloadOnDeviceAiModel() {
        val gateway = onDeviceAi ?: return
        viewModelScope.launch {
            gateway.downloadModel()
        }
    }

    fun cancelOnDeviceAiDownload() {
        onDeviceAi?.cancelDownload()
    }

    fun selectOnDeviceAiModel(preset: OnDeviceAiModelPreset) {
        viewModelScope.launch {
            settingsRepository.setInboxOnDeviceAiModelId(preset.id)
            onDeviceAi?.selectModel(preset)
        }
    }

    fun deleteOnDeviceAiModel(preset: OnDeviceAiModelPreset) {
        val gateway = onDeviceAi ?: return
        viewModelScope.launch {
            gateway.deleteModel(preset)
        }
    }

    fun runOnDeviceAiSelfTest() {
        val gateway = onDeviceAi ?: return
        viewModelScope.launch {
            gateway.runSelfTest()
        }
    }

    fun setAndroidAutoAlertsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAndroidAutoAlertsEnabled(enabled)
        }
    }

    fun setAndroidAutoAssistantCardEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setAndroidAutoAssistantCardEnabled(enabled)
        }
    }

    /** R10d: persist the notification sound switch and refresh the cached twin. */
    fun setWaterDropNotificationsEnabled(enabled: Boolean) {
        IduPiWaterDropSound.setEnabled(enabled)
        viewModelScope.launch {
            settingsRepository.setInboxWaterDropNotificationsEnabled(enabled)
        }
    }

    fun setAutoReplyEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setInboxAutoReplyEnabled(enabled)
        }
    }

    fun setAutoReplyDelay(minutes: Int) {
        viewModelScope.launch {
            settingsRepository.setInboxAutoReplyDelayMinutes(minutes)
        }
    }

    fun setAutoReplyTemplate(template: String) {
        viewModelScope.launch {
            settingsRepository.setInboxAutoReplyTemplate(template)
        }
    }

    /** Fetches the opencode model catalog for the dropdown; failure keeps free text. */
    private fun loadModels(agent: String) {
        if (agent != InboxAgentConfigState.OPENCODE) return
        viewModelScope.launch {
            _agentConfig.update { it.copy(isLoadingModels = true) }
            try {
                val models = client.getInboxModels(agent)
                _agentConfig.update { it.copy(models = models, isLoadingModels = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to load inbox models", e)
                // The catalog is a convenience: keep the free-text field.
                _agentConfig.update { it.copy(models = emptyList(), isLoadingModels = false) }
            }
        }
    }

    companion object {
        private const val TAG = "InboxSettingsVM"
    }
}
