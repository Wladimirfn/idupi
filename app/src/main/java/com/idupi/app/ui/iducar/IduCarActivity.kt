package com.idupi.app.ui.iducar

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.util.Log
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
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
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleMaintenancePolicy
import com.idupi.app.domain.model.InboxImportance
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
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

    private val statusBanner = MutableStateFlow("Toca el orbe o pulsa el botón del volante para hablar.")
    private val learningSteeringKey = MutableStateFlow(false)
    private val activeTab = MutableStateFlow(CockpitTab.COCKPIT)
    private val homeDevices = MutableStateFlow<List<LanDevice>>(emptyList())
    private val homeActionFeedback = MutableStateFlow<String?>(null)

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

        if (intent?.getBooleanExtra(EXTRA_LEARN_STEERING_KEY, false) == true) {
            learningSteeringKey.value = true
            statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        }

        refreshHomeDevices()
        observeUrgentIncomingAlerts()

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
            val recording by OfflineVoiceRecorder.isRecording.collectAsState()
            val emptyNotices = remember { MutableStateFlow<com.idupi.app.data.inbox.InboxLocalNoticeState?>(null) }
            val noticesState by (InboxLocalNoticesProvider.getOrNull()?.state ?: emptyNotices).collectAsState()

            val partition = remember(noticesState?.revision, noticesState?.items) {
                CarAudioPolicy.partitionDrivingAlerts(noticesState?.items.orEmpty())
            }

            IduCarCockpitScreen(
                garage = garage,
                groups = partition.groups,
                filteredNoiseCount = partition.filteredNoiseCount,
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
                onExit = { finish() },
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_LEARN_STEERING_KEY, false)) {
            learningSteeringKey.value = true
            statusBanner.value = "Presiona ahora el botón de voz de tu volante o control Bluetooth…"
        }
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
            val answer = withContext(Dispatchers.IO) {
                CarAssistantCoordinator.handlePrompt(applicationContext, spoken)
            }
            statusBanner.value = answer
            voice.speak(answer)
        }
    }

    private fun sendVoiceReply(target: PendingVoiceReply, spokenText: String) {
        activeVoiceJob?.cancel()
        voice.setThinking()
        activeVoiceJob = lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                CarAssistantCoordinator.replyToAlert(
                    context = applicationContext,
                    conversationKey = target.conversationKey,
                    replyText = spokenText,
                )
            }
            if (outcome.sent) {
                dismissGroup(target.group)
                statusBanner.value = "Respuesta enviada a ${target.senderLabel}: $spokenText"
                voice.speak("Respuesta enviada a ${target.senderLabel}.")
            } else {
                statusBanner.value = outcome.message
                voice.speak(outcome.message)
            }
        }
    }

    private fun runAlertsBriefing() {
        activeVoiceJob?.cancel()
        voice.stopListening(releaseFocus = false)
        voice.setThinking()
        statusBanner.value = "Preparando resumen de alertas…"
        activeVoiceJob = lifecycleScope.launch {
            val script = withContext(Dispatchers.IO) {
                val notices = InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
                val silenced = runCatching {
                    SettingsProvider.repository.inboxSettings.first().silencedConversations
                }.getOrDefault(emptySet())
                CarAssistantCoordinator.synthesizeAlertsBriefing(notices, silenced)
            }
            statusBanner.value = script
            voice.speak(script)
        }
    }

    private fun speakSingleGroup(group: CarAlertGroup) {
        val newest = group.newest
        val body = newest.summary.ifBlank { newest.text }
        val clean = CarAudioPolicy.cleanForCarTts(body, maxChars = 320)
        val countPrefix = if (group.count > 1) " (${group.count} mensajes)" else ""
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
        lifecycleScope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismiss(group.items)
        }
    }

    private fun dismissAllAlerts() {
        lifecycleScope.launch(Dispatchers.IO) {
            InboxLocalNoticesProvider.getOrNull()?.dismissAll(emptyList())
        }
        statusBanner.value = "Alertas despejadas."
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
                    if (!config.speakHighAlertsAutomatically) return@collect
                    if (voice.voiceState.value != CockpitVoiceState.IDLE ||
                        OfflineVoiceRecorder.isRecording.value
                    ) {
                        return@collect
                    }
                    val partition = CarAudioPolicy.partitionDrivingAlerts(snapshot?.items.orEmpty())
                    val urgent = partition.groups.firstOrNull {
                        it.newest.importance == InboxImportance.HIGH
                    } ?: return@collect
                    val newestId = urgent.newest.id
                    if (newestId == lastAutoSpokenNoticeId) return@collect
                    if (!autoSpeakThrottle.shouldAudiblyAlert(urgent.conversationKey, System.currentTimeMillis())) {
                        return@collect
                    }
                    lastAutoSpokenNoticeId = newestId
                    speakSingleGroup(urgent)
                }
            }
        }
    }

    companion object {
        private const val TAG = "IduCar"
        const val EXTRA_LEARN_STEERING_KEY = "com.idupi.app.iducar.LEARN_STEERING_KEY"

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
