package com.idupi.app.ui.iducar

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.car.CarAlertThrottle
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.car.CarAudioPolicy
import com.idupi.app.data.car.SteeringDoubleTapDetector
import com.idupi.app.data.inbox.InboxLocalNoticeState
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.phone.offline.OfflineVoiceRecorder
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.CarQuickApp
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarLauncherManager
import com.idupi.app.data.vehicle.IduCarThemeMode
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleGarageState
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.bridge.BridgeCallResult
import com.idupi.app.data.vehicle.bridge.IduCarBridgeClient
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.bridge.IduCarBridgeServer
import com.idupi.app.domain.model.InboxImportance
import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Platform-specific seam of the IDUCar cockpit: the things only an Activity
 * can do (permission dialogs, finishing, launching the phone app or settings).
 * The phone hosts it with [IduCarActivity]; Android Auto PROJECTION hosts it
 * with IduCarProjectionActivity.
 */
internal interface IduCarPlatform {
    fun requestMicPermission()
    fun exit()
    fun openMainApp()
    fun openAndroidSettings()
    fun openHomeSettings()
}

/**
 * State and behaviour shared by the phone cockpit ([IduCarActivity]) and the
 * Android Auto PROJECTION cockpit (IduCarProjectionActivity).
 *
 * Everything that is not Activity-specific lives here: the cockpit
 * StateFlows, the voice controller, alert/bridge polling, steering-key
 * handling and the assistant/home actions. The UI half is
 * [IduCarCockpitHostContent], which renders [IduCarCockpitScreen].
 */
internal class IduCarCockpitHost(
    private val context: Context,
    private val scope: CoroutineScope,
    val platform: IduCarPlatform,
    private val guardActions: Boolean = false,
) {

    data class RemoteBridgeSnapshot(
        val connected: Boolean = false,
        val groups: List<CarAlertGroup> = emptyList(),
        val replyableKeys: Set<String> = emptySet(),
        val filteredNoiseCount: Int = 0,
        val statusLabel: String = "Sin enlace",
    )

    private val appContext: Context = context.applicationContext ?: context
    private val garageRepo = VehicleGarageProvider.get(context)
    private val lanRepo = LanRepository.get(context)
    private val steeringDoubleTap = SteeringDoubleTapDetector()
    private val autoSpeakThrottle = CarAlertThrottle()

    private val _statusBanner = MutableStateFlow("Toca el orbe o pulsa el botón del volante para hablar.")
    val statusBanner: StateFlow<String> = _statusBanner
    private val _learningSteeringKey = MutableStateFlow(false)
    val learningSteeringKey: StateFlow<Boolean> = _learningSteeringKey
    private val _activeTab = MutableStateFlow(CockpitTab.COCKPIT)
    val activeTab: StateFlow<CockpitTab> = _activeTab
    private val _homeDevices = MutableStateFlow<List<LanDevice>>(emptyList())
    val homeDevices: StateFlow<List<LanDevice>> = _homeDevices
    private val _homeActionFeedback = MutableStateFlow<String?>(null)
    val homeActionFeedback: StateFlow<String?> = _homeActionFeedback
    private val _installedApps = MutableStateFlow<List<CarQuickApp>>(emptyList())
    val installedApps: StateFlow<List<CarQuickApp>> = _installedApps
    private val _remoteBridge = MutableStateFlow(RemoteBridgeSnapshot())
    val remoteBridge: StateFlow<RemoteBridgeSnapshot> = _remoteBridge
    private val _launcherEnabled = MutableStateFlow(false)
    val launcherEnabled: StateFlow<Boolean> = _launcherEnabled
    private val _projectedCarDisplay = MutableStateFlow(false)
    val projectedCarDisplay: StateFlow<Boolean> = _projectedCarDisplay
    private val _drivingState = MutableStateFlow<IduCarDrivingState>(IduCarDrivingState.Unknown)
    val drivingState: StateFlow<IduCarDrivingState> = _drivingState
    private val _carNightMode = MutableStateFlow<Boolean?>(null)
    val carNightMode: StateFlow<Boolean?> = _carNightMode
    private val _lastLocation = MutableStateFlow<IduCarSolarLocation?>(null)
    val lastLocation: StateFlow<IduCarSolarLocation?> = _lastLocation
    private var drivingSignals = IduCarDrivingSignals()

    val garageState: StateFlow<VehicleGarageState> = garageRepo.state

    private var pausedAuthForToken: String? = null
    private var consecutiveAuthFailures: Int = 0

    private lateinit var voice: IduCarVoiceController
    private var activeVoiceJob: Job? = null
    private var lastAutoSpokenNoticeId: String? = null
    private var urgentAlertsJob: Job? = null
    private var bridgeLoopJob: Job? = null
    private var started = false
    private var released = false

    val voiceState: StateFlow<CockpitVoiceState>
        get() = voice.voiceState
    val liveTranscript: StateFlow<String>
        get() = voice.liveTranscript
    val pendingReply: StateFlow<PendingVoiceReply?>
        get() = voice.pendingReply

    /**
     * Starts the voice controller, the initial refresh and the two
     * lifecycle-gated polling loops. Idempotent; [release] is safe even when
     * this throws halfway.
     */
    fun start(lifecycle: Lifecycle) {
        if (started) return
        started = true

        voice = IduCarVoiceController(
            context = context,
            scope = scope,
            onStatusBanner = { _statusBanner.value = it },
            onSpokenPrompt = ::dispatchAssistantPrompt,
            onSpokenReply = ::sendVoiceReply,
        )
        voice.initTts()

        refreshHomeDevices()
        refreshInstalledApps()
        _launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(context)
        observeUrgentIncomingAlerts(lifecycle)
        observeRemoteBridgeLoop(lifecycle)
    }

    /** Cancels pending work and releases TTS. Safe if [start] failed or never ran. */
    fun release() {
        if (released) return
        released = true
        activeVoiceJob?.cancel()
        activeVoiceJob = null
        urgentAlertsJob?.cancel()
        urgentAlertsJob = null
        bridgeLoopJob?.cancel()
        bridgeLoopJob = null
        if (started && ::voice.isInitialized) voice.release()
    }

    fun setStatusBanner(message: String) {
        _statusBanner.value = message
    }

    fun setProjectedCarDisplay(projected: Boolean) {
        _projectedCarDisplay.value = projected
        if (projected && _activeTab.value == CockpitTab.APPS) {
            _activeTab.value = CockpitTab.COCKPIT
        }
    }

    fun beginSteeringKeyLearning() {
        _learningSteeringKey.value = true
        _statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
    }

    fun refreshLauncherEnabled() {
        _launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(context)
    }

    // --- Driving state (T4b) -------------------------------------------------

    /** Car parking-brake sensor; null means the car reported no value. */
    fun updateParkingBrake(engaged: Boolean?) {
        drivingSignals = drivingSignals.copy(parkingBrakeEngaged = engaged)
        recomputeDrivingState()
    }

    fun updateGear(gear: IduCarGear) {
        drivingSignals = drivingSignals.copy(gear = gear)
        recomputeDrivingState()
    }

    /** Car speed in km/h (the SDK reports m/s; the sensor source converts). */
    fun updateCarSpeedKmh(speedKmh: Float?) {
        drivingSignals = drivingSignals.copy(carSpeedKmh = speedKmh)
        recomputeDrivingState()
    }

    /** Phone GPS fallback speed in km/h; only fed while the projection runs. */
    fun updateGpsSpeedKmh(speedKmh: Float?) {
        drivingSignals = drivingSignals.copy(gpsSpeedKmh = speedKmh)
        recomputeDrivingState()
    }

    /** Android Auto DRIVING_STATUS bitmask; null means not reported. */
    fun updateDriveRestrictions(restrictions: Int?) {
        drivingSignals = drivingSignals.copy(driveRestrictions = restrictions)
        recomputeDrivingState()
    }

    /** Day/night reported by the car; null keeps the persisted configuration. */
    fun setCarNightMode(night: Boolean?) {
        _carNightMode.value = night
    }

    /** Last known position, used by AUTO for sunrise/sunset. */
    fun updateLastLocation(latitude: Double, longitude: Double) {
        _lastLocation.value = IduCarSolarLocation(latitude, longitude)
    }

    private fun recomputeDrivingState() {
        _drivingState.value = DrivingStatePolicy.reduce(drivingSignals)
    }

    /**
     * Runs a UI callback from the cockpit. The projection sets [guardActions]
     * so a synchronous throw becomes a logged status-banner message instead of
     * reaching the Compose key/pointer dispatch (which would kill the process).
     * The phone keeps the previous fail-fast behaviour.
     */
    fun runAction(label: String, action: () -> Unit) {
        if (!guardActions) {
            action()
            return
        }
        try {
            action()
        } catch (t: Throwable) {
            Log.e(TAG, "cockpit action failed: $label", t)
            _statusBanner.value = "IDUCar: error en $label"
        }
    }

    fun selectTab(tab: CockpitTab) {
        _activeTab.value = tab
        if (tab == CockpitTab.HOME) refreshHomeDevices()
        if (tab == CockpitTab.APPS && _installedApps.value.isEmpty()) refreshInstalledApps()
    }

    fun togglePinApp(app: CarQuickApp) {
        scope.launch { garageRepo.toggleQuickApp(app) }
    }

    fun cycleThemeMode() {
        scope.launch {
            garageRepo.updateIduCarConfig { config ->
                val next = when (config.themeMode) {
                    IduCarThemeMode.AUTO -> IduCarThemeMode.DAY
                    IduCarThemeMode.DAY -> IduCarThemeMode.NIGHT
                    IduCarThemeMode.NIGHT -> IduCarThemeMode.AUTO
                }
                config.copy(themeMode = next)
            }
        }
    }

    fun toggleLearnKey() {
        val next = !_learningSteeringKey.value
        _learningSteeringKey.value = next
        _statusBanner.value = if (next) {
            "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        } else {
            "Aprendizaje cancelado."
        }
    }

    fun onVoiceOrbClick() {
        when (voice.voiceState.value) {
            CockpitVoiceState.LISTENING -> voice.stopListening()
            CockpitVoiceState.SPEAKING -> voice.stopSpeaking()
            else -> requestVoiceCapture(reply = null)
        }
    }

    fun stopListening() {
        voice.stopListening()
    }

    fun stopSpeaking() {
        voice.stopSpeaking()
    }

    fun requestVoiceReply(group: CarAlertGroup) {
        requestVoiceCapture(
            PendingVoiceReply(
                conversationKey = group.conversationKey,
                senderLabel = group.senderLabel,
                group = group,
            )
        )
    }

    fun requestVoiceCapture(reply: PendingVoiceReply?) {
        // Cancel any in-flight prompt/briefing job so a delayed TTS reply never
        // plays into an open microphone and creates a self-echo loop.
        activeVoiceJob?.cancel()
        activeVoiceJob = null
        voice.setPendingReply(reply)
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            platform.requestMicPermission()
            return
        }
        voice.startListening(reply)
    }

    /** Result of the phone's RECORD_AUDIO dialog (the projection never shows one). */
    fun onMicPermissionResult(granted: Boolean) {
        if (granted) {
            voice.startListening(voice.pendingReply.value)
        } else {
            _statusBanner.value = "Activa el permiso de micrófono para hablar con IDUCar."
        }
    }

    /**
     * Steering-wheel keys and learning mode. Returns true when the event was
     * consumed. Mirrors the phone Activity's former dispatchKeyEvent body.
     */
    fun handleKeyEvent(event: KeyEvent): Boolean {
        // A partially started host (projection crash guard) has no voice
        // controller yet; keys must fall through instead of crashing.
        if (!started || !::voice.isInitialized) return false

        val code = event.keyCode
        val config = garageRepo.state.value.iduCarConfig
        val isSteeringKey = VehicleMaintenancePolicy.isSteeringVoiceTrigger(code, config)

        // Consume repeat and ACTION_UP for intercepted steering keys so a long
        // press (e.g. HEADSETHOOK) never leaks out to the system assistant.
        if (!_learningSteeringKey.value && isSteeringKey) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                Log.i(TAG, "steering voice key intercepted code=$code")
                if (voice.voiceState.value == CockpitVoiceState.LISTENING) {
                    voice.stopListening()
                } else {
                    requestVoiceCapture(reply = null)
                }
            }
            return true
        }

        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (_learningSteeringKey.value) {
                if (code == KeyEvent.KEYCODE_BACK) {
                    _learningSteeringKey.value = false
                    _statusBanner.value = "Aprendizaje cancelado."
                    return true
                }
                if (code !in UNLEARNABLE_KEYS) {
                    val label = KeyEvent.keyCodeToString(code)
                    _learningSteeringKey.value = false
                    scope.launch { garageRepo.setSteeringKey(code, label) }
                    _statusBanner.value = "Botón del volante guardado: $label"
                    voice.speak("Botón del volante guardado. Ya puedes presionarlo para hablar con IDUPI.")
                    return true
                }
            }

            if (config.enableSteeringDoubleTap &&
                (code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) &&
                steeringDoubleTap.onKeyPress(code, event.eventTime)
            ) {
                Log.i(TAG, "steering double-tap intercepted code=$code")
                requestVoiceCapture(reply = null)
                return true
            }
        }
        return false
    }

    private fun dispatchAssistantPrompt(spoken: String) {
        activeVoiceJob?.cancel()
        voice.setThinking()
        _statusBanner.value = "Pensando…"
        activeVoiceJob = scope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val answer = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (val remote = IduCarBridgeClient.askAssistant(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, spoken)) {
                        is BridgeCallResult.Ok -> remote.data.message
                        is BridgeCallResult.Error -> CarAssistantCoordinator.handlePrompt(appContext, spoken)
                    }
                } else {
                    CarAssistantCoordinator.handlePrompt(appContext, spoken)
                }
            }
            _statusBanner.value = answer
            voice.speak(answer)
        }
    }

    private fun sendVoiceReply(target: PendingVoiceReply, spokenText: String) {
        activeVoiceJob?.cancel()
        voice.setThinking()
        activeVoiceJob = scope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val targetIds = target.group.items.map { it.id }.filter { it.isNotBlank() }
            val (sent, msg) = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (
                        val res = IduCarBridgeClient.sendReply(
                            hostIp = cfg.bridgeHostIp,
                            port = cfg.bridgePort,
                            token = cfg.bridgeToken,
                            conversationKey = target.conversationKey,
                            replyText = spokenText,
                            itemIds = targetIds,
                        )
                    ) {
                        is BridgeCallResult.Ok -> res.data.ok to res.data.message
                        is BridgeCallResult.Error -> false to res.message
                    }
                } else {
                    val outcome = CarAssistantCoordinator.replyToAlert(
                        context = appContext,
                        conversationKey = target.conversationKey,
                        replyText = spokenText,
                    )
                    outcome.sent to outcome.message
                }
            }
            if (sent) {
                if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
                    _remoteBridge.value = _remoteBridge.value.copy(
                        groups = _remoteBridge.value.groups.filterNot { it.conversationKey == target.conversationKey },
                        replyableKeys = _remoteBridge.value.replyableKeys - target.conversationKey,
                    )
                } else {
                    dismissGroup(target.group)
                }
                _statusBanner.value = "Respuesta enviada a ${target.senderLabel}: $spokenText"
                voice.speak("Respuesta enviada a ${target.senderLabel}.")
            } else {
                _statusBanner.value = msg
                voice.speak(msg)
            }
        }
    }

    fun runAlertsBriefing() {
        activeVoiceJob?.cancel()
        voice.stopListening(releaseFocus = false)
        voice.setThinking()
        _statusBanner.value = "Preparando resumen de alertas…"
        activeVoiceJob = scope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val script = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (val res = IduCarBridgeClient.fetchBriefing(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken)) {
                        is BridgeCallResult.Ok -> res.data.message
                        is BridgeCallResult.Error -> {
                            val snap = _remoteBridge.value
                            CarAudioPolicy.buildGroupedBriefingFallback(
                                com.idupi.app.data.car.DrivingAlertsPartition(
                                    relevantItems = snap.groups.flatMap { it.items },
                                    groups = snap.groups,
                                    filteredNoiseCount = snap.filteredNoiseCount,
                                )
                            )
                        }
                    }
                } else {
                    val notices = InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
                    val silenced = runCatching {
                        SettingsProvider.repository.inboxSettings.first().silencedConversations
                    }.getOrDefault(emptySet())
                    CarAssistantCoordinator.synthesizeAlertsBriefing(notices, silenced)
                }
            }
            _statusBanner.value = script
            voice.speak(script)
        }
    }

    fun speakSingleGroup(group: CarAlertGroup) {
        val newest = group.newest
        val body = newest.summary.ifBlank { newest.text }
        val clean = CarAudioPolicy.cleanForCarTts(body, maxChars = 320)
        val effectiveCount = maxOf(group.count, newest.stackCount)
        val countPrefix = if (effectiveCount > 1) " ($effectiveCount mensajes)" else ""
        val script = "${group.senderLabel} en ${group.appLabel}$countPrefix: $clean"
        _statusBanner.value = script
        voice.speak(script)
    }

    fun speakVehicleBriefing() {
        val state = garageRepo.state.value
        val script = VehicleMaintenancePolicy.buildVehicleSpokenBriefing(
            vehicle = state.activeVehicle,
            records = state.records,
            todayIso = LocalDate.now().toString(),
        )
        _statusBanner.value = script
        voice.speak(script)
    }

    fun toggleRecorder() {
        val result = if (OfflineVoiceRecorder.isRecording.value) {
            OfflineVoiceRecorder.stop(context)
        } else {
            voice.stopSpeaking()
            voice.stopListening()
            OfflineVoiceRecorder.start(context)
        }
        _statusBanner.value = result.message
        if (!OfflineVoiceRecorder.isRecording.value) voice.speak(result.message)
    }

    fun dismissGroup(group: CarAlertGroup) {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            val visibleIds = group.items.map { it.id }.filter { it.isNotBlank() }
            _remoteBridge.value = _remoteBridge.value.copy(
                groups = _remoteBridge.value.groups.filterNot { it.conversationKey == group.conversationKey },
                replyableKeys = _remoteBridge.value.replyableKeys - group.conversationKey,
            )
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, group.conversationKey)
                }
            }
            return
        }
        scope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismiss(group.items)
        }
    }

    fun dismissAllAlerts() {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            // M4: send ONLY the exact IDs currently visible on screen, never newly arrived unseen items.
            val visibleIds = _remoteBridge.value.groups
                .flatMap { it.items }
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
            _remoteBridge.value = _remoteBridge.value.copy(groups = emptyList(), replyableKeys = emptySet())
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                scope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, null)
                }
            }
            _statusBanner.value = "Alertas despejadas."
            return
        }
        scope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismissAll(emptyList())
        }
        _statusBanner.value = "Alertas despejadas."
    }

    fun refreshInstalledApps() {
        scope.launch(Dispatchers.IO) {
            _installedApps.value = garageRepo.loadInstalledLaunchableApps()
        }
    }

    fun launchQuickApp(app: CarQuickApp) {
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
                .onFailure { _statusBanner.value = "No se pudo abrir ${app.label}." }
        } else {
            _statusBanner.value = "${app.label} ya no está instalada."
        }
    }

    fun refreshHomeDevices() {
        scope.launch(Dispatchers.IO) {
            _homeDevices.value = lanRepo.devices().filter { it.driver != null }
        }
    }

    fun executeHomeAction(device: LanDevice, action: LanAction) {
        _homeActionFeedback.value = "Enviando a ${device.name}…"
        scope.launch(Dispatchers.IO) {
            val result = lanRepo.execute(device, action)
            _homeActionFeedback.value = "${device.name}: ${result.text}"
            withContext(Dispatchers.Main) {
                voice.speak("${device.name}: ${result.text}")
            }
        }
    }

    private fun isBridgeClientReady(cfg: IduCarConfig): Boolean =
        cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT &&
            IduCarBridgeProtocol.isAllowedBridgeHost(cfg.bridgeHostIp, allowTailscaleCgnat = true) &&
            IduCarBridgeProtocol.isValidSessionToken(cfg.bridgeToken)

    private fun observeRemoteBridgeLoop(lifecycle: Lifecycle) {
        bridgeLoopJob = scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val cfg = garageRepo.state.value.iduCarConfig
                    if (cfg.bridgeRole != IduCarBridgeRole.CAR_CLIENT) {
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    if (!isBridgeClientReady(cfg)) {
                        _remoteBridge.value = _remoteBridge.value.copy(
                            connected = false,
                            statusLabel = "Emparejar puente",
                        )
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    // Pause background polling after an auth rejection until the owner re-pairs with a new token.
                    if (pausedAuthForToken == cfg.bridgeToken) {
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    when (val res = IduCarBridgeClient.fetchAlerts(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken)) {
                        is BridgeCallResult.Ok -> {
                            pausedAuthForToken = null
                            consecutiveAuthFailures = 0
                            val groups = res.data.groups.map { IduCarBridgeProtocol.mapDtoToGroup(it) }
                            val replyable = res.data.groups.filter { it.canReply }.map { it.conversationKey }.toSet()
                            _remoteBridge.value = RemoteBridgeSnapshot(
                                connected = true,
                                groups = groups,
                                replyableKeys = replyable,
                                filteredNoiseCount = res.data.filteredNoiseCount,
                                statusLabel = "Teléfono OK",
                            )
                            maybeSpeakUrgentGroup(cfg, groups)
                        }
                        is BridgeCallResult.Error -> {
                            if (res.authFailed) {
                                consecutiveAuthFailures += 1
                                if (consecutiveAuthFailures >= MAX_CONSECUTIVE_AUTH_FAILURES) {
                                    pausedAuthForToken = cfg.bridgeToken
                                }
                            } else {
                                consecutiveAuthFailures = 0
                            }
                            _remoteBridge.value = _remoteBridge.value.copy(
                                connected = false,
                                statusLabel = if (pausedAuthForToken == cfg.bridgeToken) "Re-emparejar" else "Sin enlace",
                            )
                        }
                    }
                    delay(BRIDGE_POLL_INTERVAL_MS)
                }
            }
        }
    }

    private fun maybeSpeakUrgentGroup(config: IduCarConfig, groups: List<CarAlertGroup>) {
        if (!config.speakHighAlertsAutomatically) return
        if (voice.voiceState.value != CockpitVoiceState.IDLE || OfflineVoiceRecorder.isRecording.value) return
        val urgent = groups.firstOrNull { it.newest.importance == InboxImportance.HIGH } ?: return
        val newestId = urgent.newest.id
        if (newestId == lastAutoSpokenNoticeId) return
        if (!autoSpeakThrottle.shouldAudiblyAlert(urgent.conversationKey, System.currentTimeMillis())) return
        lastAutoSpokenNoticeId = newestId
        speakSingleGroup(urgent)
    }

    private fun observeUrgentIncomingAlerts(lifecycle: Lifecycle) {
        val provider = InboxLocalNoticesProvider.getOrNull() ?: return
        urgentAlertsJob = scope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                provider.state.collect { snapshot ->
                    val config = garageRepo.state.value.iduCarConfig
                    if (config.bridgeRole == IduCarBridgeRole.CAR_CLIENT) return@collect
                    val partition = CarAudioPolicy.partitionDrivingAlerts(snapshot?.items.orEmpty())
                    maybeSpeakUrgentGroup(config, partition.groups)
                }
            }
        }
    }

    companion object {
        private const val TAG = "IduCar"
        private const val BRIDGE_POLL_INTERVAL_MS = 3_000L
        private const val MAX_CONSECUTIVE_AUTH_FAILURES = 3

        /** System/volume keys that learning mode must never hijack. */
        private val UNLEARNABLE_KEYS = setOf(
            KeyEvent.KEYCODE_HOME,
            KeyEvent.KEYCODE_APP_SWITCH,
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE,
        )
    }
}

/**
 * Renders the shared cockpit for [host]. All collection and derivation lives
 * here, identical to the phone Activity's former setContent block, so the car
 * screen and the phone see the same state and run the same callbacks.
 */
@Composable
internal fun IduCarCockpitHostContent(host: IduCarCockpitHost) {
    val garage by host.garageState.collectAsState()
    val vState by host.voiceState.collectAsState()
    val transcript by host.liveTranscript.collectAsState()
    val replyTarget by host.pendingReply.collectAsState()
    val banner by host.statusBanner.collectAsState()
    val learning by host.learningSteeringKey.collectAsState()
    val tab by host.activeTab.collectAsState()
    val lanList by host.homeDevices.collectAsState()
    val homeMsg by host.homeActionFeedback.collectAsState()
    val allApps by host.installedApps.collectAsState()
    val remote by host.remoteBridge.collectAsState()
    val hostStatus by IduCarBridgeServer.status.collectAsState()
    val isLauncher by host.launcherEnabled.collectAsState()
    val isProjected by host.projectedCarDisplay.collectAsState()
    val driving by host.drivingState.collectAsState()
    val carNight by host.carNightMode.collectAsState()
    val lastLocation by host.lastLocation.collectAsState()
    val recording by OfflineVoiceRecorder.isRecording.collectAsState()
    val emptyNotices = remember { MutableStateFlow<InboxLocalNoticeState?>(null) }
    val noticesState by (InboxLocalNoticesProvider.getOrNull()?.state ?: emptyNotices).collectAsState()

    // Re-evaluate AUTO at least once a minute so the cockpit switches by
    // itself at dawn/dusk; the 30 s tick keeps a minute boundary worst-case.
    val now by produceState(initialValue = ZonedDateTime.now()) {
        while (true) {
            delay(30_000L)
            value = ZonedDateTime.now()
        }
    }
    val nightMode = IduCarThemePolicy.isNight(
        mode = garage.iduCarConfig.themeMode,
        carNight = carNight,
        location = lastLocation,
        now = now,
    )

    val localPartition = remember(noticesState?.revision, noticesState?.items) {
        CarAudioPolicy.partitionDrivingAlerts(noticesState?.items.orEmpty())
    }
    val isCarClient = garage.iduCarConfig.bridgeRole == IduCarBridgeRole.CAR_CLIENT
    val activeGroups = if (isCarClient) remote.groups else localPartition.groups
    val activeNoiseCount = if (isCarClient) remote.filteredNoiseCount else localPartition.filteredNoiseCount
    val remoteReplyableKeys = if (isCarClient) remote.replyableKeys else null
    val bridgeLabel = when (garage.iduCarConfig.bridgeRole) {
        IduCarBridgeRole.STANDALONE -> null
        IduCarBridgeRole.PHONE_HOST -> if (hostStatus.running) "Host :${hostStatus.port}" else "Host off"
        IduCarBridgeRole.CAR_CLIENT -> remote.statusLabel
    }
    val bridgeConnected = when (garage.iduCarConfig.bridgeRole) {
        IduCarBridgeRole.STANDALONE -> false
        IduCarBridgeRole.PHONE_HOST -> hostStatus.running
        IduCarBridgeRole.CAR_CLIENT -> remote.connected
    }

    IduCarCockpitScreen(
        garage = garage,
        groups = activeGroups,
        remoteReplyableKeys = remoteReplyableKeys,
        filteredNoiseCount = activeNoiseCount,
        bridgeStatusLabel = bridgeLabel,
        bridgeConnected = bridgeConnected,
        projectedCarDisplay = isProjected,
        drivingState = driving,
        themeMode = garage.iduCarConfig.themeMode,
        nightMode = nightMode,
        launcherEnabled = isLauncher,
        installedApps = allApps,
        voiceState = vState,
        liveTranscript = transcript,
        statusBanner = banner,
        learningSteeringKey = learning,
        activeTab = tab,
        isRecording = recording,
        replyTarget = replyTarget,
        homeDevices = lanList,
        homeFeedback = homeMsg,
        onSelectTab = { selected -> host.runAction("seleccionar pestaña") { host.selectTab(selected) } },
        onVoiceOrbClick = {
            host.runAction("voz") {
                when (vState) {
                    CockpitVoiceState.LISTENING -> host.stopListening()
                    CockpitVoiceState.SPEAKING -> host.stopSpeaking()
                    else -> host.requestVoiceCapture(reply = null)
                }
            }
        },
        onReadSummary = { host.runAction("resumen de alertas") { host.runAlertsBriefing() } },
        onToggleRecorder = { host.runAction("grabadora") { host.toggleRecorder() } },
        onVehicleStatus = { host.runAction("estado del vehículo") { host.speakVehicleBriefing() } },
        onReadAlert = { group -> host.runAction("leer alerta") { host.speakSingleGroup(group) } },
        onVoiceReplyAlert = { group -> host.runAction("responder alerta") { host.requestVoiceReply(group) } },
        onDismissAlert = { group -> host.runAction("descartar alerta") { host.dismissGroup(group) } },
        onDismissAllAlerts = { host.runAction("limpiar alertas") { host.dismissAllAlerts() } },
        onLaunchQuickApp = { app -> host.runAction("abrir app") { host.launchQuickApp(app) } },
        onTogglePinApp = { app -> host.runAction("fijar app") { host.togglePinApp(app) } },
        onRefreshApps = { host.runAction("actualizar apps") { host.refreshInstalledApps() } },
        onOpenMainApp = { host.runAction("abrir IDUPI") { host.platform.openMainApp() } },
        onOpenAndroidSettings = { host.runAction("abrir ajustes") { host.platform.openAndroidSettings() } },
        onOpenHomeSettings = { host.runAction("ajustes del launcher") { host.platform.openHomeSettings() } },
        onToggleLearnKey = { host.runAction("aprendizaje del volante") { host.toggleLearnKey() } },
        onCycleThemeMode = { host.runAction("tema") { host.cycleThemeMode() } },
        onRunLanAction = { device, action -> host.runAction("acción del hogar") { host.executeHomeAction(device, action) } },
        onExit = { host.runAction("salir") { host.platform.exit() } },
    )
}
