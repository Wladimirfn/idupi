package com.idupi.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.FinanceSettings
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Ajustes > Finanzas (finance ledger S6): the master switch and the per-app
 * choices. Persisted through the shared settings repository, exactly like the
 * Alertas and Calendario sections.
 */
class FinanceSettingsViewModel(
    private val settings: SettingsRepository = SettingsProvider.repository,
) : ViewModel() {

    val financeSettings: StateFlow<FinanceSettings> = settings.financeSettings.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = FinanceSettings(),
    )

    fun setEnabled(enabled: Boolean) {
        viewModelScope.launch { settings.setFinanceFromNotificationsEnabled(enabled) }
    }

    fun setAppEnabled(appId: String, enabled: Boolean) {
        viewModelScope.launch { settings.setFinanceAppEnabled(appId, enabled) }
    }
}
