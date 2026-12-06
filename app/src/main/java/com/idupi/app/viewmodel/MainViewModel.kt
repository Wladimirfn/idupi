package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.settings.AgentCatalogReadState
import com.idupi.app.data.settings.AppSettingsProvider
import com.idupi.app.data.settings.AppSettingsSync
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.AppAgentPartial
import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppThemePartial
import com.idupi.app.domain.model.ServerStatus
import com.idupi.app.domain.model.ThemeColors
import com.idupi.app.domain.model.ThemeMode
import com.idupi.app.domain.model.ThemePreset
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.domain.model.agentBindingPatch
import com.idupi.app.domain.model.agentCatalogFor
import com.idupi.app.domain.model.bindingFor
import com.idupi.app.domain.model.effortForModelChange
import com.idupi.app.domain.model.modelsForProvider
import com.idupi.app.domain.model.providersWithActiveKeys
import com.idupi.app.domain.model.toAppThemeColors
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
    private val settingsRepository: SettingsRepository = SettingsProvider.repository,
    appSettingsSync: AppSettingsSync? = null,
) : ViewModel() {

    private val client get() = clientSource.client

    /**
     * Injected in tests, installed by `IduPiApp.onCreate` in production. When
     * null (JVM tests) the theme setters keep writing DataStore directly, so
     * the existing offline behaviour stays intact.
     */
    private val sync: AppSettingsSync? = appSettingsSync ?: AppSettingsProvider.getOrNull()

    private val _status = MutableStateFlow<ServerStatus?>(null)
    val status = _status.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    /**
     * Persisted theme choice (T9). AppNavigation resolves it into the palette
     * passed to IDUPITheme, so a change in Ajustes applies app-wide at once;
     * DataStore keeps it across restarts and P3 mirrors the server value.
     */
    val themeSettings: StateFlow<ThemeSettings> =
        settingsRepository.themeSettings.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = ThemeSettings(),
        )

    /** Server-backed theme + agent body, with its options for the Agente card. */
    val appSettings: StateFlow<AppSettings> =
        sync?.settings ?: MutableStateFlow(AppSettings()).asStateFlow()

    val appSettingsOffline: StateFlow<Boolean> =
        sync?.offline ?: MutableStateFlow(false).asStateFlow()

    val appSettingsError: StateFlow<String?> =
        sync?.error ?: MutableStateFlow(null).asStateFlow()

    val agentCatalogReadState: StateFlow<AgentCatalogReadState> =
        sync?.catalogReadState ?: MutableStateFlow(AgentCatalogReadState(loading = false)).asStateFlow()

    fun retryAgentCatalog() {
        sync?.retryAgentCatalog()
    }

    private fun usesAgentBindings(settings: AppSettings): Boolean =
        sync?.catalogReadState?.value?.unsupported == false &&
            settings.options.agentCatalogs.containsKey(settings.agent.terminalAgentId)

    fun clearError() {
        _errorMessage.value = null
    }

    fun clearAppSettingsError() {
        sync?.clearError()
    }

    init {
        refreshStatus()
    }

    fun setThemeMode(mode: ThemeMode) {
        applyTheme(AppThemePartial(mode = mode.name)) {
            settingsRepository.setThemeMode(mode)
        }
    }

    fun setThemePreset(preset: ThemePreset) {
        applyTheme(AppThemePartial(preset = preset.name)) {
            settingsRepository.setThemePreset(preset)
        }
    }

    fun setCustomThemeColors(colors: ThemeColors) {
        applyTheme(AppThemePartial(custom = colors.toAppThemeColors())) {
            settingsRepository.setCustomColors(colors)
        }
    }

    // --- Agente card (P3) --------------------------------------------------

    /** Changing the harness resets provider/model to its first valid choice. */
    fun setAgent(agent: String) {
        val current = appSettings.value
        val provider = current.options.providers[agent]?.firstOrNull()
        val model = current.options.models[agent]?.firstOrNull()
        updateAgent(AppAgentPartial(agent = agent, provider = provider, model = model))
    }

    fun setAgentProvider(provider: String) {
        val current = appSettings.value
        if (!usesAgentBindings(current)) {
            updateAgent(AppAgentPartial(provider = provider))
            return
        }
        val agentId = current.agent.terminalAgentId
        val catalog = current.agentCatalogFor(agentId)
        if (providersWithActiveKeys(catalog).none { it.id == provider }) return
        val binding = current.agent.bindingFor(agentId)
        val model = modelsForProvider(catalog, provider).let { models ->
            models.firstOrNull { it.id == binding.model } ?: models.firstOrNull()
        }
        updateAgent(
            agentBindingPatch(
                agent = current.agent,
                agentId = agentId,
                provider = provider,
                model = model?.id,
                effort = model?.let { effortForModelChange(it) }?.takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun setAgentModel(model: String) {
        val current = appSettings.value
        if (!usesAgentBindings(current)) {
            updateAgent(AppAgentPartial(model = model))
            return
        }
        val agentId = current.agent.terminalAgentId
        val catalog = current.agentCatalogFor(agentId)
        val binding = current.agent.bindingFor(agentId)
        val activeProviders = providersWithActiveKeys(catalog).map { it.id }
        val providerId = binding.provider.takeIf { it in activeProviders }
            ?: activeProviders.firstOrNull()
            ?: return
        val selected = modelsForProvider(catalog, providerId).firstOrNull { it.id == model } ?: return
        updateAgent(
            agentBindingPatch(
                agent = current.agent,
                agentId = agentId,
                provider = selected.provider,
                model = selected.id,
                effort = effortForModelChange(selected).takeIf { it.isNotEmpty() },
            ),
        )
    }

    fun setAgentEffort(effort: String) {
        val current = appSettings.value
        if (!usesAgentBindings(current)) {
            updateAgent(AppAgentPartial(effort = effort))
            return
        }
        updateAgent(
            agentBindingPatch(
                agent = current.agent,
                agentId = current.agent.terminalAgentId,
                effort = effort,
            ),
        )
    }

    fun setTerminalAgent(terminalAgentId: String) {
        updateAgent(AppAgentPartial(terminalAgentId = terminalAgentId))
    }

    private fun updateAgent(patch: AppAgentPartial) {
        val writer = sync ?: return
        viewModelScope.launch { writer.updateAgent(patch) }
    }

    private fun applyTheme(patch: AppThemePartial, offlineFallback: suspend () -> Unit) {
        viewModelScope.launch {
            val writer = sync
            if (writer != null) writer.updateTheme(patch) else offlineFallback()
        }
    }

    fun refreshStatus() {
        viewModelScope.launch {
            try {
                _status.value = client.getStatus()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Failed to refresh server status", e)
                _errorMessage.value = "No se pudo cargar el estado: ${e.localizedMessage}"
            }
        }
    }

    companion object {
        private const val TAG = "MainViewModel"
    }
}
