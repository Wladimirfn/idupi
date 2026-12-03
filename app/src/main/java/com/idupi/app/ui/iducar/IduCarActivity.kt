package com.idupi.app.ui.iducar

import android.Manifest
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.idupi.app.MainActivity
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.car.CarAlertThrottle
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.car.CarAudioPolicy
import com.idupi.app.data.car.SteeringDoubleTapDetector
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
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.data.vehicle.bridge.BridgeCallResult
import com.idupi.app.data.vehicle.bridge.IduCarBridgeClient
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.bridge.IduCarBridgeServer
import com.idupi.app.domain.model.InboxImportance
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen landscape automotive cockpit ("IDUCar" — Phase 1).
 *
 * Thin Activity host coordinating immersive window mode, hardware steering-wheel
 * key capture, [IduCarVoiceController], live driving alerts, quick-launch apps,
 * and local smart-home toggles. UI layers live in [IduCarCockpitUi.kt] and
 * [IduCarPanels.kt].
 */
class IduCarActivity : ComponentActivity() {

    private val garageRepo by lazy { VehicleGarageProvider.get(this) }
    private val lanRepo by lazy { LanRepository.get(this) }
    private val steeringDoubleTap = SteeringDoubleTapDetector()
    private val autoSpeakThrottle = CarAlertThrottle()

    private data class RemoteBridgeSnapshot(
        val connected: Boolean = false,
        val groups: List<CarAlertGroup> = emptyList(),
        val replyableKeys: Set<String> = emptySet(),
        val filteredNoiseCount: Int = 0,
        val statusLabel: String = "Sin enlace",
    )

    private val statusBanner = MutableStateFlow("Toca el orbe o pulsa el botón del volante para hablar.")
    private val learningSteeringKey = MutableStateFlow(false)
    private val activeTab = MutableStateFlow(CockpitTab.COCKPIT)
    private val homeDevices = MutableStateFlow<List<LanDevice>>(emptyList())
    private val homeActionFeedback = MutableStateFlow<String?>(null)
    private val installedApps = MutableStateFlow<List<CarQuickApp>>(emptyList())
    private val remoteBridge = MutableStateFlow(RemoteBridgeSnapshot())
    private val launcherEnabled = MutableStateFlow(false)
    private val projectedCarDisplay = MutableStateFlow(false)
    private var launchedAsHome: Boolean = false
    private var pausedAuthForToken: String? = null
    private var consecutiveAuthFailures: Int = 0

    private lateinit var voice: IduCarVoiceController
    private var activeVoiceJob: Job? = null
    private var lastAutoSpokenNoticeId: String? = null

    private val micPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            voice.startListening(voice.pendingReply.value)
        } else {
            statusBanner.value = "Activa el permiso de micrófono para hablar con IDUCar."
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val isProjected = detectProjectedCarDisplay(intent)
        projectedCarDisplay.value = isProjected
        // Obey Android Auto parked-app adaptive layout guidelines: never force
        // orientation on a car display; keep landscape lock only on handheld phone.
        if (!isProjected) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyImmersiveFullscreen()

        voice = IduCarVoiceController(
            context = this,
            scope = lifecycleScope,
            onStatusBanner = { statusBanner.value = it },
            onSpokenPrompt = ::dispatchAssistantPrompt,
            onSpokenReply = ::sendVoiceReply,
        )
        voice.initTts()

        launchedAsHome = isHomeLaunchIntent(intent)
        if (isInternalLearnExtra(intent)) {
            learningSteeringKey.value = true
            statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        }

        // M6: when running as the device's Home launcher, Back returns to the
        // voice cockpit instead of calling finish() and flickering Home.
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (activeTab.value != CockpitTab.COCKPIT) {
                        activeTab.value = CockpitTab.COCKPIT
                    } else if (!launchedAsHome) {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        refreshHomeDevices()
        refreshInstalledApps()
        launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(this)
        observeUrgentIncomingAlerts()
        observeRemoteBridgeLoop()

        setContent {
            val garage by garageRepo.state.collectAsState()
            val vState by voice.voiceState.collectAsState()
            val transcript by voice.liveTranscript.collectAsState()
            val replyTarget by voice.pendingReply.collectAsState()
            val banner by statusBanner.collectAsState()
            val learning by learningSteeringKey.collectAsState()
            val tab by activeTab.collectAsState()
            val lanList by homeDevices.collectAsState()
            val homeMsg by homeActionFeedback.collectAsState()
            val allApps by installedApps.collectAsState()
            val remote by remoteBridge.collectAsState()
            val hostStatus by IduCarBridgeServer.status.collectAsState()
            val isLauncher by launcherEnabled.collectAsState()
            val isProjected by projectedCarDisplay.collectAsState()
            val recording by OfflineVoiceRecorder.isRecording.collectAsState()
            val emptyNotices = remember { MutableStateFlow<com.idupi.app.data.inbox.InboxLocalNoticeState?>(null) }
            val noticesState by (InboxLocalNoticesProvider.getOrNull()?.state ?: emptyNotices).collectAsState()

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
                onSelectTab = { selected ->
                    activeTab.value = selected
                    if (selected == CockpitTab.HOME) refreshHomeDevices()
                    if (selected == CockpitTab.APPS && installedApps.value.isEmpty()) refreshInstalledApps()
                },
                onVoiceOrbClick = {
                    when (vState) {
                        CockpitVoiceState.LISTENING -> voice.stopListening()
                        CockpitVoiceState.SPEAKING -> voice.stopSpeaking()
                        else -> requestVoiceCapture(reply = null)
                    }
                },
                onReadSummary = ::runAlertsBriefing,
                onToggleRecorder = ::toggleRecorder,
                onVehicleStatus = ::speakVehicleBriefing,
                onReadAlert = ::speakSingleGroup,
                onVoiceReplyAlert = { group ->
                    requestVoiceCapture(
                        PendingVoiceReply(
                            conversationKey = group.conversationKey,
                            senderLabel = group.senderLabel,
                            group = group,
                        )
                    )
                },
                onDismissAlert = ::dismissGroup,
                onDismissAllAlerts = ::dismissAllAlerts,
                onLaunchQuickApp = ::launchQuickApp,
                onTogglePinApp = { app ->
                    lifecycleScope.launch { garageRepo.toggleQuickApp(app) }
                },
                onRefreshApps = ::refreshInstalledApps,
                onOpenMainApp = {
                    startActivity(
                        Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                },
                onOpenAndroidSettings = { IduCarLauncherManager.openAndroidSettings(this) },
                onOpenHomeSettings = { IduCarLauncherManager.openHomeLauncherSettings(this) },
                onToggleLearnKey = {
                    val next = !learningSteeringKey.value
                    learningSteeringKey.value = next
                    statusBanner.value = if (next) {
                        "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
                    } else {
                        "Aprendizaje cancelado."
                    }
                },
                onToggleNightMode = {
                    lifecycleScope.launch {
                        garageRepo.updateIduCarConfig { it.copy(nightMode = !it.nightMode) }
                    }
                },
                onRunLanAction = ::executeHomeAction,
                onExit = {
                    if (launchedAsHome) {
                        IduCarLauncherManager.openHomeLauncherSettings(this)
                    } else {
                        finish()
                    }
                },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val isProjected = detectProjectedCarDisplay(intent)
        projectedCarDisplay.value = isProjected
        requestedOrientation = if (isProjected) {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
        if (isProjected && activeTab.value == CockpitTab.APPS) {
            activeTab.value = CockpitTab.COCKPIT
        }
        if (isHomeLaunchIntent(intent)) launchedAsHome = true
        if (isInternalLearnExtra(intent)) {
            learningSteeringKey.value = true
            statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        }
    }

    override fun onResume() {
        super.onResume()
        launcherEnabled.value = IduCarLauncherManager.isLauncherEnabled(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyImmersiveFullscreen()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val config = garageRepo.state.value.iduCarConfig
        val isSteeringKey = VehicleMaintenancePolicy.isSteeringVoiceTrigger(code, config)

        // Consume repeat and ACTION_UP for intercepted steering keys so a long
        // press (e.g. HEADSETHOOK) never leaks out to the system assistant.
        if (!learningSteeringKey.value && isSteeringKey) {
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
            if (learningSteeringKey.value) {
                if (code == KeyEvent.KEYCODE_BACK) {
                    learningSteeringKey.value = false
                    statusBanner.value = "Aprendizaje cancelado."
                    return true
                }
                if (code !in UNLEARNABLE_KEYS) {
                    val label = KeyEvent.keyCodeToString(code)
                    learningSteeringKey.value = false
                    lifecycleScope.launch { garageRepo.setSteeringKey(code, label) }
                    statusBanner.value = "Botón del volante guardado: $label"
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
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        activeVoiceJob?.cancel()
        if (::voice.isInitialized) voice.release()
        super.onDestroy()
    }

    private fun applyImmersiveFullscreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val controller = WindowInsetsControllerCompat(window, window.decorView)
        controller.systemBarsBehavior =
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun requestVoiceCapture(reply: PendingVoiceReply?) {
        // Cancel any in-flight prompt/briefing job so a delayed TTS reply never
        // plays into an open microphone and creates a self-echo loop.
        activeVoiceJob?.cancel()
        activeVoiceJob = null
        voice.setPendingReply(reply)
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            return
        }
        voice.startListening(reply)
    }

    private fun dispatchAssistantPrompt(spoken: String) {
        activeVoiceJob?.cancel()
        voice.setThinking()
        statusBanner.value = "Pensando…"
        activeVoiceJob = lifecycleScope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val answer = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (val remote = IduCarBridgeClient.askAssistant(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, spoken)) {
                        is BridgeCallResult.Ok -> remote.data.message
                        is BridgeCallResult.Error -> CarAssistantCoordinator.handlePrompt(applicationContext, spoken)
                    }
                } else {
                    CarAssistantCoordinator.handlePrompt(applicationContext, spoken)
                }
            }
            statusBanner.value = answer
            voice.speak(answer)
        }
    }

    private fun sendVoiceReply(target: PendingVoiceReply, spokenText: String) {
        activeVoiceJob?.cancel()
        voice.setThinking()
        activeVoiceJob = lifecycleScope.launch {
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
                        context = applicationContext,
                        conversationKey = target.conversationKey,
                        replyText = spokenText,
                    )
                    outcome.sent to outcome.message
                }
            }
            if (sent) {
                if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
                    remoteBridge.value = remoteBridge.value.copy(
                        groups = remoteBridge.value.groups.filterNot { it.conversationKey == target.conversationKey },
                        replyableKeys = remoteBridge.value.replyableKeys - target.conversationKey,
                    )
                } else {
                    dismissGroup(target.group)
                }
                statusBanner.value = "Respuesta enviada a ${target.senderLabel}: $spokenText"
                voice.speak("Respuesta enviada a ${target.senderLabel}.")
            } else {
                statusBanner.value = msg
                voice.speak(msg)
            }
        }
    }

    private fun runAlertsBriefing() {
        activeVoiceJob?.cancel()
        voice.stopListening(releaseFocus = false)
        voice.setThinking()
        statusBanner.value = "Preparando resumen de alertas…"
        activeVoiceJob = lifecycleScope.launch {
            val cfg = garageRepo.state.value.iduCarConfig
            val script = withContext(Dispatchers.IO) {
                if (isBridgeClientReady(cfg)) {
                    when (val res = IduCarBridgeClient.fetchBriefing(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken)) {
                        is BridgeCallResult.Ok -> res.data.message
                        is BridgeCallResult.Error -> {
                            val snap = remoteBridge.value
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
            statusBanner.value = script
            voice.speak(script)
        }
    }

    private fun speakSingleGroup(group: CarAlertGroup) {
        val newest = group.newest
        val body = newest.summary.ifBlank { newest.text }
        val clean = CarAudioPolicy.cleanForCarTts(body, maxChars = 320)
        val effectiveCount = maxOf(group.count, newest.stackCount)
        val countPrefix = if (effectiveCount > 1) " ($effectiveCount mensajes)" else ""
        val script = "${group.senderLabel} en ${group.appLabel}$countPrefix: $clean"
        statusBanner.value = script
        voice.speak(script)
    }

    private fun speakVehicleBriefing() {
        val state = garageRepo.state.value
        val script = VehicleMaintenancePolicy.buildVehicleSpokenBriefing(
            vehicle = state.activeVehicle,
            records = state.records,
            todayIso = LocalDate.now().toString(),
        )
        statusBanner.value = script
        voice.speak(script)
    }

    private fun toggleRecorder() {
        val result = if (OfflineVoiceRecorder.isRecording.value) {
            OfflineVoiceRecorder.stop(this)
        } else {
            voice.stopSpeaking()
            voice.stopListening()
            OfflineVoiceRecorder.start(this)
        }
        statusBanner.value = result.message
        if (!OfflineVoiceRecorder.isRecording.value) voice.speak(result.message)
    }

    private fun dismissGroup(group: CarAlertGroup) {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            val visibleIds = group.items.map { it.id }.filter { it.isNotBlank() }
            remoteBridge.value = remoteBridge.value.copy(
                groups = remoteBridge.value.groups.filterNot { it.conversationKey == group.conversationKey },
                replyableKeys = remoteBridge.value.replyableKeys - group.conversationKey,
            )
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, group.conversationKey)
                }
            }
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismiss(group.items)
        }
    }

    private fun dismissAllAlerts() {
        val cfg = garageRepo.state.value.iduCarConfig
        if (cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT) {
            // M4: send ONLY the exact IDs currently visible on screen, never newly arrived unseen items.
            val visibleIds = remoteBridge.value.groups
                .flatMap { it.items }
                .map { it.id }
                .filter { it.isNotBlank() }
                .distinct()
            remoteBridge.value = remoteBridge.value.copy(groups = emptyList(), replyableKeys = emptySet())
            if (isBridgeClientReady(cfg) && visibleIds.isNotEmpty()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    IduCarBridgeClient.dismiss(cfg.bridgeHostIp, cfg.bridgePort, cfg.bridgeToken, visibleIds, null)
                }
            }
            statusBanner.value = "Alertas despejadas."
            return
        }
        lifecycleScope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismissAll(emptyList())
        }
        statusBanner.value = "Alertas despejadas."
    }

    private fun refreshInstalledApps() {
        lifecycleScope.launch(Dispatchers.IO) {
            installedApps.value = garageRepo.loadInstalledLaunchableApps()
        }
    }

    private fun isHomeLaunchIntent(intent: Intent?): Boolean =
        intent?.hasCategory(Intent.CATEGORY_HOME) == true ||
            intent?.hasCategory(Intent.CATEGORY_CAR_DOCK) == true

    private fun detectProjectedCarDisplay(intent: Intent?): Boolean {
        val displayId = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display?.displayId }.getOrNull() ?: Display.DEFAULT_DISPLAY
        } else {
            Display.DEFAULT_DISPLAY
        }
        if (displayId != Display.DEFAULT_DISPLAY) return true
        if (intent?.hasCategory(CATEGORY_CAR_LAUNCHER) == true) return true
        return intent?.component?.className == AUTO_PARKED_ALIAS_CLASS
    }

    /** Only honor steering-key learning when launched explicitly via the unexported activity. */
    private fun isInternalLearnExtra(intent: Intent?): Boolean =
        intent?.getBooleanExtra(EXTRA_LEARN_STEERING_KEY, false) == true &&
            intent.component?.className == IduCarActivity::class.java.name

    private fun isBridgeClientReady(cfg: IduCarConfig): Boolean =
        cfg.bridgeRole == IduCarBridgeRole.CAR_CLIENT &&
            IduCarBridgeProtocol.isAllowedBridgeHost(cfg.bridgeHostIp, allowTailscaleCgnat = true) &&
            IduCarBridgeProtocol.isValidSessionToken(cfg.bridgeToken)

    private fun observeRemoteBridgeLoop() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    val cfg = garageRepo.state.value.iduCarConfig
                    if (cfg.bridgeRole != IduCarBridgeRole.CAR_CLIENT) {
                        delay(BRIDGE_POLL_INTERVAL_MS)
                        continue
                    }
                    if (!isBridgeClientReady(cfg)) {
                        remoteBridge.value = remoteBridge.value.copy(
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
                            remoteBridge.value = RemoteBridgeSnapshot(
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
                            remoteBridge.value = remoteBridge.value.copy(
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

    private fun launchQuickApp(app: CarQuickApp) {
        val intent = packageManager.getLaunchIntentForPackage(app.packageName)
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { startActivity(intent) }
                .onFailure { statusBanner.value = "No se pudo abrir ${app.label}." }
        } else {
            statusBanner.value = "${app.label} ya no está instalada."
        }
    }

    private fun refreshHomeDevices() {
        lifecycleScope.launch(Dispatchers.IO) {
            homeDevices.value = lanRepo.devices().filter { it.driver != null }
        }
    }

    private fun executeHomeAction(device: LanDevice, action: LanAction) {
        homeActionFeedback.value = "Enviando a ${device.name}…"
        lifecycleScope.launch(Dispatchers.IO) {
            val result = lanRepo.execute(device, action)
            homeActionFeedback.value = "${device.name}: ${result.text}"
            withContext(Dispatchers.Main) {
                voice.speak("${device.name}: ${result.text}")
            }
        }
    }

    private fun observeUrgentIncomingAlerts() {
        val provider = InboxLocalNoticesProvider.getOrNull() ?: return
        lifecycleScope.launch {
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
        const val EXTRA_LEARN_STEERING_KEY = "com.idupi.app.iducar.LEARN_STEERING_KEY"
        private const val CATEGORY_CAR_LAUNCHER = "android.intent.category.CAR_LAUNCHER"
        private const val AUTO_PARKED_ALIAS_CLASS = "com.idupi.app.ui.iducar.IduCarAutoParkedAlias"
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
