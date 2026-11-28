package com.idupi.app.viewmodel

import android.os.Build
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.IduPiApp
import com.idupi.app.data.phone.PhoneStatusReporting
import com.idupi.app.data.phone.approval.ApprovalCardText
import com.idupi.app.data.phone.approval.ApprovalDecisionFlow
import com.idupi.app.data.phone.approval.PendingApprovalsStore
import com.idupi.app.data.phone.approval.PhoneApprovals
import com.idupi.app.data.phone.control.PhoneCommandLog
import com.idupi.app.data.phone.control.PhoneCommandLogEntry
import com.idupi.app.data.phone.guardian.GuardianCatalog
import com.idupi.app.data.phone.guardian.GuardianEntry
import com.idupi.app.data.phone.guardian.GuardianLevel
import com.idupi.app.data.phone.guardian.GuardianReport
import com.idupi.app.data.phone.guardian.GuardianRunner
import com.idupi.app.data.phone.guardian.GuardianScheduler
import com.idupi.app.data.phone.guardian.GuardianSource
import com.idupi.app.data.phone.guardian.GuardianStore
import com.idupi.app.data.phone.guardian.GuardianSuggestion
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.PhoneApproval
import com.idupi.app.domain.model.PhoneApprovalDecisionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Feedback for the manual "Enviar ahora" action. */
data class PhoneAgentReportState(
    val isSending: Boolean = false,
    val success: Boolean? = null,
    val message: String? = null,
)

/** Pending phone approvals shown in Ajustes (phone-approvals T2). */
data class PhoneApprovalsState(
    val pending: List<PhoneApproval> = emptyList(),
    val decidingIds: Set<String> = emptySet(),
    val message: String? = null,
)

/** "Guardián del teléfono" card state (phone-guardian T2). */
data class PhoneGuardianState(
    val enabled: Boolean = false,
    val entries: List<GuardianEntry> = emptyList(),
    val suggestions: List<GuardianSuggestion> = emptyList(),
    val report: GuardianReport? = null,
    val busy: Boolean = false,
    val message: String? = null,
)

/** "Dispositivos de tu Wi-Fi" card state (lan-devices T1). */
data class PhoneLanState(
    val scanning: Boolean = false,
    val devices: List<LanDevice> = emptyList(),
    val selectedId: String? = null,
    val busyId: String? = null,
    val pinDeviceId: String? = null,
    val pinSubmitting: Boolean = false,
    val message: String? = null,
)

/**
 * Ajustes > Asistente del teléfono (phone-agent T2/T3 + phone-approvals T2): the
 * persisted "send status to the PC" switch, the "control from the PC" master
 * switch, the manual report feedback, the recent command log and the pending
 * approval list.
 *
 * The accessibility and READ_PHONE_STATE grants are platform state, not durable
 * settings, so the screen re-reads them on resume instead of this ViewModel.
 *
 * Pending approvals come from the process-wide [PendingApprovalsStore]
 * (phone-approvals T4), the same list Alertas reads, so a decision made in
 * either place removes the row from both. The poll that fills it lives in
 * [PhoneApprovals] and is not duplicated here.
 *
 * [reportNow] and [approvalDecision] are injectable so JVM tests drive a real
 * reporter/decider over [com.idupi.app.FakeIduPiClient] instead of the Android
 * collectors; [commandLog] is injectable for the same reason.
 */
class PhoneAgentSettingsViewModel(
    private val settingsRepository: SettingsRepository = SettingsProvider.repository,
    commandLog: StateFlow<List<PhoneCommandLogEntry>> = PhoneCommandLog.entries,
    private val pendingStore: PendingApprovalsStore = PhoneApprovals.pendingStore,
    private val approvalDecision: () -> ApprovalDecisionFlow = {
        PhoneApprovals.decisionFlow(IduPiApp.instance)
    },
    private val refreshPendingApprovals: suspend () -> Boolean = {
        PhoneApprovals.refreshPending()
    },
    private val guardianStore: () -> GuardianStore = { GuardianStore(IduPiApp.instance) },
    private val guardianRunner: () -> GuardianRunner = { GuardianRunner(IduPiApp.instance) },
    private val guardianCatalog: () -> List<GuardianSuggestion> = {
        GuardianCatalog.load(IduPiApp.instance)
    },
    private val guardianInstalled: () -> Set<String> = {
        IduPiApp.instance.packageManager
            .getInstalledPackages(0)
            .mapTo(mutableSetOf()) { it.packageName }
    },
    private val lanRepository: () -> LanRepository = { LanRepository.get(IduPiApp.instance) },
    private val reportNow: suspend () -> Boolean = { PhoneStatusReporting.reportNow() },
) : ViewModel() {

    val phoneStatusEnabled: StateFlow<Boolean> = settingsRepository.phoneStatusEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    val phoneControlEnabled: StateFlow<Boolean> = settingsRepository.phoneControlEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val phoneBubbleEnabled: StateFlow<Boolean> = settingsRepository.phoneBubbleEnabled
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Newest first, capped by [PhoneCommandLog]. Payload-free by construction. */
    val recentCommands: StateFlow<List<PhoneCommandLogEntry>> = commandLog

    private val _reportState = MutableStateFlow(PhoneAgentReportState())
    val reportState: StateFlow<PhoneAgentReportState> = _reportState.asStateFlow()

    private val _approvals = MutableStateFlow(PhoneApprovalsState())
    val approvals: StateFlow<PhoneApprovalsState> = _approvals.asStateFlow()

    private val _guardian = MutableStateFlow(PhoneGuardianState())
    val guardian: StateFlow<PhoneGuardianState> = _guardian.asStateFlow()

    private val _lan = MutableStateFlow(PhoneLanState())
    val lan: StateFlow<PhoneLanState> = _lan.asStateFlow()

    init {
        // The store is process-wide (phone-approvals T4): mirroring it here
        // keeps the Ajustes card in step with a decision made in Alertas or in
        // the notification, with no second poll.
        viewModelScope.launch {
            pendingStore.pending.collect { pending ->
                _approvals.update { it.copy(pending = pending) }
            }
        }
    }

    fun setPhoneStatusEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPhoneStatusEnabled(enabled)
        }
    }

    fun setPhoneControlEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPhoneControlEnabled(enabled)
        }
    }

    fun setPhoneBubbleEnabled(enabled: Boolean) {
        viewModelScope.launch {
            settingsRepository.setPhoneBubbleEnabled(enabled)
        }
    }

    // --- phone guardian (phone-guardian T2) --------------------------------

    /** Re-reads the persisted state plus the OEM suggestions for this phone. */
    fun refreshGuardian() {
        viewModelScope.launch { refreshGuardianNow() }
    }

    fun setGuardianEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val store = guardianStore()
            store.setEnabled(enabled)
            GuardianScheduler.setEnabled(IduPiApp.instance, enabled)
            if (enabled) {
                guardianRunner().runPass(screenOff = false)
            } else {
                // Off means normal behaviour again; the watch list stays so
                // turning it back on re-applies the owner's choices.
                guardianRunner().restoreAll()
            }
            refreshGuardianNow()
        }
    }

    /** "Sugeridas": one tap adds the suggested OEM package at its catalog level. */
    fun addGuardianSuggestion(suggestion: GuardianSuggestion) {
        viewModelScope.launch {
            val store = guardianStore()
            store.add(
                packageName = suggestion.packageName,
                level = suggestion.level,
                source = GuardianSource.SUGGESTED,
            )
            store.setEnabled(true)
            GuardianScheduler.setEnabled(IduPiApp.instance, true)
            val entry = store.load().entries
                .firstOrNull { it.packageName == suggestion.packageName }
            if (entry != null) guardianRunner().applyEntry(entry)
            refreshGuardianNow()
        }
    }

    fun setGuardianLevel(packageName: String, level: GuardianLevel) {
        viewModelScope.launch {
            val store = guardianStore()
            store.setLevel(packageName, level)
            val state = store.load()
            val entry = state.entries.firstOrNull { it.packageName == packageName }
            if (entry != null && state.enabled) guardianRunner().applyEntry(entry)
            refreshGuardianNow()
        }
    }

    fun removeGuardianEntry(packageName: String) {
        viewModelScope.launch {
            val store = guardianStore()
            val entry = store.load().entries.firstOrNull { it.packageName == packageName }
            store.remove(packageName)
            if (entry != null) {
                guardianRunner().restoreEntry(entry)
            } else {
                guardianRunner().restorePackage(packageName)
            }
            refreshGuardianNow()
        }
    }

    /** "Pasar ahora": one pass with the current list, even off schedule. */
    fun runGuardianNow() {
        if (_guardian.value.busy) return
        _guardian.update { it.copy(busy = true, message = null) }
        viewModelScope.launch {
            try {
                if (!guardianStore().load().enabled) {
                    _guardian.update {
                        it.copy(busy = false, message = "Enciende el guardián primero.")
                    }
                    return@launch
                }
                guardianRunner().runPass(screenOff = false)
                refreshGuardianNow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "guardian pass failed: ${error.javaClass.simpleName}")
                _guardian.update {
                    it.copy(busy = false, message = "No se pudo pasar el guardián.")
                }
            }
        }
    }

    fun clearGuardianMessage() {
        _guardian.update { it.copy(message = null) }
    }

    // --- LAN devices (lan-devices T1) --------------------------------------

    fun refreshLanDevices() {
        viewModelScope.launch { refreshLanNow() }
    }

    fun scanLanDevices() {
        if (_lan.value.scanning) return
        _lan.update { it.copy(scanning = true, message = null) }
        viewModelScope.launch {
            try {
                val devices = lanRepository().scan()
                _lan.update {
                    it.copy(
                        scanning = false,
                        devices = devices,
                        message = if (devices.isEmpty()) {
                            "No encontré dispositivos. Revisa que estén en la misma Wi-Fi."
                        } else {
                            null
                        },
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "lan scan failed: ${error.javaClass.simpleName}")
                _lan.update {
                    it.copy(scanning = false, message = "No pude buscar dispositivos.")
                }
            }
        }
    }

    fun pairLanDevice(id: String) {
        val device = _lan.value.devices.firstOrNull { it.id == id } ?: return
        if (_lan.value.busyId != null) return
        _lan.update {
            it.copy(
                busyId = id,
                message = if (device.paired) null else "Acepta el aviso en la TV.",
            )
        }
        viewModelScope.launch {
            try {
                val result = lanRepository().pair(device)
                _lan.update {
                    it.copy(
                        busyId = null,
                        message = result.text,
                        pinDeviceId = if (result.needsPin) id else null,
                    )
                }
                refreshLanNow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "lan pair failed: ${error.javaClass.simpleName}")
                _lan.update {
                    it.copy(busyId = null, message = "No pude vincular el dispositivo.")
                }
            }
        }
    }

    fun runLanAction(id: String, action: String, value: String? = null) {
        val device = _lan.value.devices.firstOrNull { it.id == id } ?: return
        val parsed = LanAction.parse(action, value)
        if (parsed == null) {
            _lan.update { it.copy(message = "No entiendo esa acción.") }
            return
        }
        if (_lan.value.busyId != null) return
        _lan.update { it.copy(busyId = id, message = null) }
        viewModelScope.launch {
            try {
                val result = lanRepository().execute(device, parsed)
                _lan.update { it.copy(busyId = null, message = result.text) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "lan action failed: ${error.javaClass.simpleName}")
                _lan.update {
                    it.copy(busyId = null, message = "No pude controlar el dispositivo.")
                }
            }
        }
    }

    fun submitLanPin(pin: String) {
        val deviceId = _lan.value.pinDeviceId ?: return
        val device = _lan.value.devices.firstOrNull { it.id == deviceId } ?: return
        if (_lan.value.pinSubmitting) return
        _lan.update { it.copy(pinSubmitting = true, message = null) }
        viewModelScope.launch {
            try {
                val result = lanRepository().pair(device, pin)
                _lan.update {
                    it.copy(pinSubmitting = false, pinDeviceId = null, message = result.text)
                }
                if (result.ok) refreshLanNow()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "lan pin failed: ${error.javaClass.simpleName}")
                _lan.update {
                    it.copy(
                        pinSubmitting = false,
                        pinDeviceId = null,
                        message = "No pude enviar el PIN.",
                    )
                }
            }
        }
    }

    fun cancelLanPin() {
        _lan.update { it.copy(pinDeviceId = null, pinSubmitting = false) }
    }

    fun selectLanDevice(id: String?) {
        _lan.update { it.copy(selectedId = if (it.selectedId == id) null else id) }
    }

    fun clearLanMessage() {
        _lan.update { it.copy(message = null) }
    }

    private suspend fun refreshLanNow() {
        val devices = withContext(Dispatchers.IO) { lanRepository().devices() }
        _lan.update { state ->
            state.copy(
                devices = devices,
                selectedId = state.selectedId?.takeIf { id -> devices.any { it.id == id } },
                pinDeviceId = state.pinDeviceId?.takeIf { id -> devices.any { it.id == id } },
            )
        }
    }

    private suspend fun refreshGuardianNow() {
        val loaded = withContext(Dispatchers.IO) { guardianStore().load() }
        val suggestions = withContext(Dispatchers.IO) {
            GuardianCatalog.suggestions(
                catalog = guardianCatalog(),
                manufacturer = Build.MANUFACTURER,
                installed = guardianInstalled(),
                watched = loaded.entries.mapTo(mutableSetOf()) { it.packageName },
            )
        }
        _guardian.update {
            it.copy(
                enabled = loaded.enabled,
                entries = loaded.entries,
                suggestions = suggestions,
                report = loaded.lastReport,
                busy = false,
            )
        }
    }

    fun sendNow() {
        // Set synchronously: two taps in the same frame must not start two posts,
        // and the UI disables the button on the very next recomposition.
        if (_reportState.value.isSending) return
        _reportState.value = PhoneAgentReportState(isSending = true)
        viewModelScope.launch {
            val sent = try {
                reportNow()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Never log or display captured status values: only the kind of
                // failure is safe to record.
                Log.w(TAG, "manual phone status report failed: ${e.javaClass.simpleName}")
                false
            }
            _reportState.value = PhoneAgentReportState(
                isSending = false,
                success = sent,
                message = if (sent) MESSAGE_SENT else MESSAGE_FAILED,
            )
        }
    }

    fun clearFeedback() {
        _reportState.value = PhoneAgentReportState()
    }

    // --- Pending approvals (phone-approvals T2/T4) ------------------------

    /**
     * Refreshes the shared pending list once when the section becomes visible.
     * The 10 s poll lives in [PhoneApprovals] while phone control is on, so this
     * only shortens the wait for a card the owner is already looking at.
     */
    fun startApprovalPolling() {
        viewModelScope.launch { refreshApprovalsNow() }
    }

    /**
     * Swallows a refused refresh: the PC may be off, and the card keeps the last
     * list instead of dropping it.
     */
    private suspend fun refreshApprovalsNow() {
        try {
            refreshPendingApprovals()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "pending approval refresh failed: ${e.javaClass.simpleName}")
        }
    }

    fun approveApproval(approval: PhoneApproval) = decide(approval, approve = true)

    fun rejectApproval(approval: PhoneApproval) = decide(approval, approve = false)

    fun clearApprovalsMessage() {
        _approvals.update { it.copy(message = null) }
    }

    private fun decide(approval: PhoneApproval, approve: Boolean) {
        val id = approval.id
        if (id.isBlank() || id in _approvals.value.decidingIds) return
        _approvals.update { it.copy(decidingIds = it.decidingIds + id) }
        viewModelScope.launch {
            try {
                val result = approvalDecision().decide(approval, approve)
                val message = when (result) {
                    is PhoneApprovalDecisionResult.Decided ->
                        if (approve) ApprovalCardText.MESSAGE_APPROVED
                        else ApprovalCardText.MESSAGE_REJECTED
                    is PhoneApprovalDecisionResult.Conflict,
                    PhoneApprovalDecisionResult.NotFound,
                    -> ApprovalCardText.MESSAGE_NO_LONGER_VALID
                }
                _approvals.update { it.copy(message = message) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "approval decision failed: ${e.javaClass.simpleName}")
                _approvals.update { it.copy(message = ApprovalCardText.MESSAGE_DECISION_FAILED) }
            } finally {
                _approvals.update { it.copy(decidingIds = it.decidingIds - id) }
            }
        }
    }

    companion object {
        private const val TAG = "PhoneAgentVM"

        const val MESSAGE_SENT = "Estado enviado a la PC."
        const val MESSAGE_FAILED = "No se pudo enviar. Revisa la conexión con la PC."

        /** Same cadence as the calendar proposal poll. */
        const val APPROVAL_POLL_MS = 10_000L

        const val MESSAGE_NO_LONGER_VALID = ApprovalCardText.MESSAGE_NO_LONGER_VALID
        const val MESSAGE_DECISION_FAILED = ApprovalCardText.MESSAGE_DECISION_FAILED
        const val MESSAGE_LOAD_FAILED = "No se pudieron cargar las aprobaciones."
        const val MESSAGE_APPROVED = ApprovalCardText.MESSAGE_APPROVED
        const val MESSAGE_REJECTED = ApprovalCardText.MESSAGE_REJECTED
    }
}
