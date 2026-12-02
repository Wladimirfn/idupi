package com.idupi.app.data.car

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.ToneGenerator
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import android.view.KeyEvent
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.media.MediaBrowserServiceCompat
import androidx.media.utils.MediaConstants
import com.idupi.app.R
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.inbox.ai.OnDeviceAiProvider
import com.idupi.app.data.phone.bubble.MicPermission
import com.idupi.app.data.phone.memory.PhoneMemoryProvider
import com.idupi.app.data.phone.offline.OfflineVoiceRecorder
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.domain.model.InboxItem
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native Android Auto media & hands-free assistant service.
 *
 * Uses `<uses name="media" />` + [MediaBrowserServiceCompat] so the IDUPI icon
 * appears directly on real vehicle head units (e.g. Suzuki Celerio 2023 wired
 * Android Auto) even for sideloaded APKs when "Unknown Sources" is enabled in
 * Android Auto Developer Settings.
 *
 * Security: [onGetRoot] verifies both UID-to-package ownership and system/updated-system
 * status so untrusted third-party apps cannot spoof Android Auto to read alerts or
 * invoke assistant commands.
 */
class IdupiCarMediaService : MediaBrowserServiceCompat() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var audioManager: AudioManager

    private val focusLock = Any()
    private var focusRequest: AudioFocusRequest? = null

    private val ttsLock = Any()
    private var tts: TextToSpeech? = null
    @Volatile
    private var ttsReady = false
    @Volatile
    private var pendingUtterance: PendingSpeech? = null
    @Volatile
    private var activeUtteranceId: String? = null

    private val playerLock = Any()
    private var mediaPlayer: MediaPlayer? = null
    private var activeTaskJob: Job? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val steeringDetector = SteeringDoubleTapDetector()
    private var carSpeechRecognizer: SpeechRecognizer? = null
    @Volatile
    private var voiceListeningActive = false
    @Volatile
    private var destroyed = false
    @Volatile
    private var foregroundActive = false

    @Volatile
    private var cachedRawAlerts: List<InboxItem> = emptyList()
    @Volatile
    private var cachedSilenced: Set<String> = emptySet()
    @Volatile
    private var cachedAlerts: List<InboxItem> = emptyList()
    @Volatile
    private var cachedRecordings: List<CarRecordingEntry> = emptyList()
    @Volatile
    private var activeQueueKind: QueueKind = QueueKind.NONE
    @Volatile
    private var activeQueueIndex: Int = 0
    @Volatile
    private var lastSpokenTitle: String = "IDUPI"
    @Volatile
    private var lastSpokenBody: String = ""
    @Volatile
    private var currentCoverArtRes: Int = R.drawable.ic_car_cover_brand

    private val utteranceCounter = AtomicInteger(1)

    private data class PendingSpeech(val title: String, val subtitle: String, val text: String)

    private enum class QueueKind { NONE, ALERTS, RECORDINGS }

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> pauseActivePlayback()
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        ensureMediaChannel()

        mediaSession = MediaSessionCompat(this, TAG).apply {
            setCallback(sessionCallback)
            setPlaybackState(
                buildPlaybackState(
                    state = PlaybackStateCompat.STATE_PAUSED,
                    positionMs = 0L,
                ),
            )
            setMetadata(
                buildMetadata(
                    id = CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING,
                    title = "IDUPI listo en el auto",
                    subtitle = "Elige Alertas, Asistente o Grabaciones",
                ),
            )
            isActive = true
        }
        sessionToken = mediaSession.sessionToken

        initTts()
        observeLiveState()
        Log.i(TAG, "Android Auto media service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_START_VOICE_LISTEN) {
            Log.i(TAG, "hands-free voice trigger received via service action")
            startHandsFreeListening()
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        destroyed = true
        activeTaskJob?.cancel()
        scope.cancel()
        stopVoiceListening()
        stopAudioPlaybackLocked()
        synchronized(ttsLock) {
            activeUtteranceId = null
            pendingUtterance = null
            ttsReady = false
            runCatching { tts?.stop() }
            runCatching { tts?.shutdown() }
            tts = null
        }
        abandonAudioFocus()
        demoteForeground()
        runCatching {
            mediaSession.isActive = false
            mediaSession.release()
        }
        Log.i(TAG, "Android Auto media service destroyed")
        super.onDestroy()
    }

    override fun onGetRoot(
        clientPackageName: String,
        clientUid: Int,
        rootHints: Bundle?,
    ): BrowserRoot? {
        if (!isTrustedCaller(clientPackageName, clientUid)) {
            Log.w(TAG, "rejected untrusted media browser client uid=$clientUid")
            return null
        }
        val extras = Bundle().apply {
            putInt(
                MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
            putInt(
                MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
            putBoolean(MediaConstants.BROWSER_SERVICE_EXTRAS_KEY_SEARCH_SUPPORTED, true)
        }
        return BrowserRoot(CarAudioPolicy.ROOT_ID, extras)
    }

    override fun onLoadChildren(
        parentId: String,
        result: Result<MutableList<MediaBrowserCompat.MediaItem>>,
    ) {
        result.detach()
        scope.launch {
            val nodes = try {
                when (parentId) {
                    CarAudioPolicy.ROOT_ID -> {
                        val alerts = loadOpenAlerts()
                        val recs = loadRecordings()
                        CarAudioPolicy.buildRootTabs(
                            openAlertsCount = alerts.size,
                            isRecording = OfflineVoiceRecorder.isRecording.value,
                            recordingsCount = recs.size,
                        )
                    }
                    CarAudioPolicy.TAB_ALERTS -> {
                        val alerts = loadOpenAlerts()
                        CarAudioPolicy.buildAlertsTabItems(alerts)
                    }
                    CarAudioPolicy.TAB_ASSISTANT -> {
                        val memories = PhoneMemoryProvider.getOrNull()?.snapshot()?.memories.orEmpty()
                        CarAudioPolicy.buildAssistantTabItems(
                            lastAnswer = CarAssistantCoordinator.lastAnswer.value,
                            isRecording = OfflineVoiceRecorder.isRecording.value,
                            notesCount = CarAudioPolicy.countNotes(memories),
                            remindersCount = CarAudioPolicy.countReminders(memories),
                        )
                    }
                    CarAudioPolicy.TAB_RECORDINGS -> {
                        val recs = loadRecordings()
                        CarAudioPolicy.buildRecordingsTabItems(recs)
                    }
                    else -> emptyList()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "onLoadChildren($parentId) failed: ${error.javaClass.simpleName}")
                emptyList()
            }
            result.sendResult(nodes.map(::toMediaItem).toMutableList())
        }
    }

    private fun isTrustedCaller(clientPackageName: String, clientUid: Int): Boolean {
        val ownUid = Process.myUid()
        if (clientUid == ownUid || clientUid == Process.SYSTEM_UID) return true
        val uidPackages = runCatching { packageManager.getPackagesForUid(clientUid) }.getOrNull()
        if (uidPackages == null || clientPackageName !in uidPackages) return false
        val appInfo = runCatching { packageManager.getApplicationInfo(clientPackageName, 0) }.getOrNull()
            ?: return false
        val isSystem = (appInfo.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0
        return CarAudioPolicy.isTrustedMediaBrowserClient(
            packageName = clientPackageName,
            clientUid = clientUid,
            ownUid = ownUid,
            isSystemOrUpdatedSystemApp = isSystem,
        )
    }

    private val sessionCallback = object : MediaSessionCompat.Callback() {

        override fun onMediaButtonEvent(mediaButtonEvent: Intent?): Boolean {
            val event = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
            } else {
                @Suppress("DEPRECATION")
                mediaButtonEvent?.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
            }
            if (event != null &&
                event.action == KeyEvent.ACTION_DOWN &&
                event.repeatCount == 0 &&
                (event.keyCode == KeyEvent.KEYCODE_MEDIA_NEXT ||
                    event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                    event.keyCode == KeyEvent.KEYCODE_HEADSETHOOK)
            ) {
                if (steeringDetector.onKeyPress(event.keyCode, event.eventTime)) {
                    Log.i(TAG, "steering-wheel double-tap detected (key=${event.keyCode}) -> hands-free voice")
                    startHandsFreeListening()
                    return true
                }
            }
            return super.onMediaButtonEvent(mediaButtonEvent)
        }

        override fun onCustomAction(action: String?, extras: Bundle?) {
            when (action) {
                ACTION_CUSTOM_LISTEN -> startHandsFreeListening()
                ACTION_CUSTOM_BRIEFING -> onPlayFromMediaId(CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING, null)
                ACTION_CUSTOM_RECORD -> onPlayFromMediaId(CarAudioPolicy.ITEM_TOGGLE_RECORDER, null)
            }
        }

        override fun onPlay() {
            if (voiceListeningActive) {
                stopVoiceListening()
            }
            val resumedPos = synchronized(playerLock) {
                val player = mediaPlayer
                if (player != null && !player.isPlaying) {
                    if (requestCarAudioFocus(transientDuck = false)) {
                        runCatching { player.start() }
                        player.currentPosition.toLong()
                    } else {
                        -2L
                    }
                } else {
                    -1L
                }
            }
            if (resumedPos >= 0L) {
                promoteForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, "Reproduciendo audio", "IDUPI")
                updateState(PlaybackStateCompat.STATE_PLAYING, resumedPos)
                return
            }
            if (resumedPos == -2L) return
            if (lastSpokenBody.isNotBlank()) {
                speakInCar(lastSpokenTitle, lastSpokenBody, lastSpokenBody)
            } else {
                onPlayFromMediaId(CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING, null)
            }
        }

        override fun onPause() {
            stopVoiceListening()
            pauseActivePlayback()
        }

        override fun onStop() {
            activeTaskJob?.cancel()
            stopVoiceListening()
            stopAudioPlaybackLocked()
            abandonAudioFocus()
            if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
            updateState(PlaybackStateCompat.STATE_STOPPED, 0L)
        }

        override fun onSkipToNext() {
            skipQueue(delta = +1)
        }

        override fun onSkipToPrevious() {
            skipQueue(delta = -1)
        }

        override fun onPlayFromMediaId(mediaId: String?, extras: Bundle?) {
            val id = mediaId ?: return
            activeTaskJob?.cancel()
            activeTaskJob = scope.launch {
                handlePlayMediaId(id)
            }
        }

        override fun onPlayFromSearch(query: String?, extras: Bundle?) {
            val trimmed = query?.trim().orEmpty()
            activeTaskJob?.cancel()
            activeTaskJob = scope.launch {
                if (trimmed.isEmpty()) {
                    handlePlayMediaId(CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING)
                } else {
                    handleVoiceSearch(trimmed)
                }
            }
        }
    }

    private suspend fun handlePlayMediaId(mediaId: String) {
        when {
            mediaId == CarAudioPolicy.ITEM_LISTEN_DIRECT -> {
                startHandsFreeListening()
            }

            mediaId == CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING -> {
                val open = loadOpenAlerts()
                activeQueueKind = if (open.isNotEmpty()) QueueKind.ALERTS else QueueKind.NONE
                activeQueueIndex = 0
                currentCoverArtRes = R.drawable.ic_car_alerts
                setSessionMetadata(
                    id = CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING,
                    title = "Generando resumen inteligente…",
                    subtitle = "Priorizando tus mensajes reales",
                )
                updateState(PlaybackStateCompat.STATE_BUFFERING, 0L)
                val script = CarAssistantCoordinator.synthesizeAlertsBriefing(
                    allItems = cachedRawAlerts,
                    silencedConversations = cachedSilenced,
                )
                speakInCar(
                    title = "Resumen de alertas",
                    subtitle = script,
                    text = script,
                    coverArtRes = R.drawable.ic_car_alerts,
                )
            }

            mediaId.startsWith(CarAudioPolicy.ITEM_ALERT_PREFIX) -> {
                val targetId = mediaId.removePrefix(CarAudioPolicy.ITEM_ALERT_PREFIX)
                val open = loadOpenAlerts()
                val idx = open.indexOfFirst { it.id == targetId }
                val item = if (idx >= 0) open[idx] else null
                if (item == null) {
                    activeQueueKind = QueueKind.NONE
                    speakInCar("Alertas", "Esa alerta ya fue cerrada.", "Esa alerta ya fue cerrada.", R.drawable.ic_car_alerts)
                } else {
                    activeQueueKind = QueueKind.ALERTS
                    activeQueueIndex = idx
                    val script = CarAudioPolicy.buildAlertReadoutScript(item)
                    val title = item.sender.ifBlank { item.conversation }.ifBlank { "Alerta" }
                    speakInCar(title = title, subtitle = script, text = script, coverArtRes = R.drawable.ic_car_alerts)
                }
            }

            mediaId == CarAudioPolicy.ITEM_ASK_ASSISTANT_CARD -> {
                activeQueueKind = QueueKind.NONE
                val posted = CarMessagingBridge.postAssistantCard(
                    context = this,
                    messageText = CarMessagingBridge.DEFAULT_ASSISTANT_PROMPT,
                    alertUser = true,
                )
                val msg = if (posted) {
                    "Tarjeta de voz enviada. Toca Responder en la pantalla del auto para hablar con IDUPI."
                } else {
                    "Activa el permiso de notificaciones de IDUPI para responder desde la pantalla del auto."
                }
                speakInCar("Hablar con IDUPI", msg, msg)
            }

            mediaId == CarAudioPolicy.ITEM_REPEAT_LAST_ANSWER -> {
                activeQueueKind = QueueKind.NONE
                val last = CarAssistantCoordinator.lastAnswer.value
                val text = last?.takeIf { it.isNotBlank() }
                    ?: "Todavía no hay una respuesta reciente del asistente."
                speakInCar("Última respuesta", text, text)
            }

            mediaId == CarAudioPolicy.ITEM_READ_NOTES_REMINDERS -> {
                activeQueueKind = QueueKind.NONE
                val memories = PhoneMemoryProvider.getOrNull()?.snapshot()?.memories.orEmpty()
                val script = CarAudioPolicy.buildNotesAndRemindersScript(memories)
                speakInCar("Recordatorios y notas", script, script)
            }

            mediaId == CarAudioPolicy.ITEM_TOGGLE_RECORDER -> {
                activeQueueKind = QueueKind.NONE
                if (OfflineVoiceRecorder.isRecording.value) {
                    val stopped = withContext(Dispatchers.IO) { OfflineVoiceRecorder.stop(this@IdupiCarMediaService) }
                    demoteForeground()
                    notifyChildrenChanged(CarAudioPolicy.ROOT_ID)
                    notifyChildrenChanged(CarAudioPolicy.TAB_ASSISTANT)
                    notifyChildrenChanged(CarAudioPolicy.TAB_RECORDINGS)
                    speakInCar("Grabador de voz", stopped.message, stopped.message)
                } else {
                    // Release TTS & audio focus and promote to microphone FGS BEFORE capturing audio.
                    stopAudioPlaybackLocked()
                    abandonAudioFocus()
                    promoteForeground(
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                        "Grabando nota de voz",
                        "IDUPI en Android Auto",
                    )
                    val started = withContext(Dispatchers.IO) { OfflineVoiceRecorder.start(this@IdupiCarMediaService) }
                    notifyChildrenChanged(CarAudioPolicy.ROOT_ID)
                    notifyChildrenChanged(CarAudioPolicy.TAB_ASSISTANT)
                    if (started.ok) {
                        setSessionMetadata(
                            id = CarAudioPolicy.ITEM_TOGGLE_RECORDER,
                            title = "Grabando nota de voz…",
                            subtitle = "Toca «Detener grabación» al terminar",
                        )
                        updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
                    } else {
                        demoteForeground()
                        speakInCar("Grabador de voz", started.message, started.message)
                    }
                }
            }

            mediaId == CarAudioPolicy.ITEM_SPEAK_STATUS -> {
                activeQueueKind = QueueKind.NONE
                val open = loadOpenAlerts()
                val script = buildLiveStatusScript(open.size)
                speakInCar("Estado de IDUPI", script, script)
            }

            mediaId == CarAudioPolicy.ITEM_EMPTY_RECORDINGS -> {
                activeQueueKind = QueueKind.NONE
                val msg = "No tienes grabaciones guardadas todavía."
                speakInCar("Grabaciones", msg, msg)
            }

            mediaId.startsWith(CarAudioPolicy.ITEM_RECORDING_PREFIX) -> {
                val targetId = mediaId.removePrefix(CarAudioPolicy.ITEM_RECORDING_PREFIX)
                val recs = loadRecordings()
                val idx = recs.indexOfFirst { it.id == targetId }
                val rec = if (idx >= 0) recs[idx] else null
                if (rec == null) {
                    activeQueueKind = QueueKind.NONE
                    speakInCar("Grabaciones", "No se encontró esa grabación.", "No se encontró esa grabación.")
                } else {
                    activeQueueKind = QueueKind.RECORDINGS
                    activeQueueIndex = idx
                    playAudioRecording(rec)
                }
            }
        }
    }

    private suspend fun handleVoiceSearch(query: String) {
        activeQueueKind = QueueKind.NONE
        val wasRecording = OfflineVoiceRecorder.isRecording.value
        setSessionMetadata(
            id = "idupi_search",
            title = "Consultando a IDUPI…",
            subtitle = query,
        )
        updateState(PlaybackStateCompat.STATE_BUFFERING, 0L)
        if (!wasRecording) {
            // If query starts voice recording, ensure microphone FGS is ready on Android 14+.
            val intent = com.idupi.app.data.phone.offline.OfflineAssistantPolicy.match(query)
            if (intent == com.idupi.app.data.phone.offline.OfflineAssistantIntent.StartRecording) {
                stopAudioPlaybackLocked()
                abandonAudioFocus()
                promoteForeground(
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
                    "Grabando nota de voz",
                    "IDUPI en Android Auto",
                )
            }
        }
        val answer = CarAssistantCoordinator.handlePrompt(this, query)
        notifyChildrenChanged(CarAudioPolicy.ROOT_ID)
        notifyChildrenChanged(CarAudioPolicy.TAB_ASSISTANT)
        // Never play TTS over a freshly started voice recording.
        if (!wasRecording && OfflineVoiceRecorder.isRecording.value) {
            setSessionMetadata(
                id = CarAudioPolicy.ITEM_TOGGLE_RECORDER,
                title = "Grabando nota de voz…",
                subtitle = "Di «corta la grabación» al terminar",
            )
            updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
            return
        }
        if (wasRecording && !OfflineVoiceRecorder.isRecording.value) {
            demoteForeground()
            notifyChildrenChanged(CarAudioPolicy.TAB_RECORDINGS)
        }
        speakInCar(title = "IDUPI", subtitle = answer, text = answer, coverArtRes = R.drawable.ic_car_assistant)
    }

    /**
     * Hands-free direct voice capture in the car using Android's on-device/system
     * [SpeechRecognizer] under `FOREGROUND_SERVICE_TYPE_MICROPHONE`.
     *
     * Triggered from the Now Playing custom action, the Asistente grid tile,
     * the phone's digital assistant key (`AssistEntryActivity`), or a
     * steering-wheel double-tap — zero root and zero Google Assistant takeover.
     */
    private fun startHandsFreeListening() {
        if (destroyed) return
        if (!MicPermission.isGranted(this)) {
            speakInCar(
                title = "Permiso de micrófono",
                subtitle = "Activa el micrófono en IDUPI",
                text = "Activa el permiso de micrófono en IDUPI para hablar manos libres desde el auto.",
                coverArtRes = R.drawable.ic_car_mic,
            )
            return
        }
        if (OfflineVoiceRecorder.isRecording.value) {
            speakInCar(
                title = "Grabación activa",
                subtitle = "Detén la grabación antes de dictar",
                text = "Hay una grabación en curso. Detenla primero para hablar con el asistente.",
                coverArtRes = R.drawable.ic_car_stop,
            )
            return
        }

        activeTaskJob?.cancel()
        stopAudioPlaybackLocked()
        abandonAudioFocus()

        promoteForeground(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            "IDUPI te escucha…",
            "Habla ahora en manos libres",
        )
        currentCoverArtRes = R.drawable.ic_car_mic
        setSessionMetadata(
            id = CarAudioPolicy.ITEM_LISTEN_DIRECT,
            title = "Escuchando…",
            subtitle = "Habla ahora — IDUPI te responde al instante",
        )
        updateState(PlaybackStateCompat.STATE_BUFFERING, 0L)

        // Short gentle cockpit readiness chime before opening the microphone.
        runCatching {
            val tone = ToneGenerator(AudioManager.STREAM_MUSIC, 65)
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 110)
            mainHandler.postDelayed({ runCatching { tone.release() } }, 180L)
        }

        mainHandler.postDelayed({
            if (destroyed) return@postDelayed
            beginSpeechRecognizerOnMain()
        }, 140L)
    }

    private fun beginSpeechRecognizerOnMain() {
        if (destroyed) return
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            voiceListeningActive = false
            demoteForeground()
            speakInCar(
                title = "Reconocimiento no disponible",
                subtitle = "Usa la tarjeta Responder",
                text = "El reconocimiento de voz directo no está disponible en este teléfono. Usa la tarjeta Responder.",
                coverArtRes = R.drawable.ic_car_assistant,
            )
            return
        }

        stopVoiceListeningInternalOnMain()
        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(this) }.getOrNull()
        if (recognizer == null) {
            voiceListeningActive = false
            demoteForeground()
            return
        }
        carSpeechRecognizer = recognizer
        voiceListeningActive = true

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                setSessionMetadata(
                    id = CarAudioPolicy.ITEM_LISTEN_DIRECT,
                    title = "Escuchando…",
                    subtitle = "Di tu pregunta o comando ahora",
                )
            }

            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                setSessionMetadata(
                    id = CarAudioPolicy.ITEM_LISTEN_DIRECT,
                    title = "Procesando voz…",
                    subtitle = "Consultando a IDUPI",
                )
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    setSessionMetadata(
                        id = CarAudioPolicy.ITEM_LISTEN_DIRECT,
                        title = "Escuchando…",
                        subtitle = partial,
                    )
                }
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                stopVoiceListeningInternalOnMain()
                if (spoken.isEmpty()) {
                    demoteForeground()
                    speakInCar(
                        title = "IDUPI",
                        subtitle = "No se escuchó voz",
                        text = "No alcancé a escucharte. Toca Hablar o presiona dos veces Siguiente en el volante.",
                        coverArtRes = R.drawable.ic_car_assistant,
                    )
                    return
                }
                activeTaskJob?.cancel()
                activeTaskJob = scope.launch {
                    handleVoiceSearch(spoken)
                }
            }

            override fun onError(error: Int) {
                Log.w(TAG, "car speech recognizer error=$error")
                stopVoiceListeningInternalOnMain()
                demoteForeground()
                val message = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
                    -> "No te escuché. Toca Hablar o presiona dos veces Siguiente en el volante."
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
                    -> "Sin señal para dictado por red. Prueba la tarjeta Responder o vuelve a intentar."
                    else -> "No se pudo abrir el micrófono en este momento."
                }
                speakInCar(
                    title = "IDUPI",
                    subtitle = message,
                    text = message,
                    coverArtRes = R.drawable.ic_car_assistant,
                )
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-419")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-419")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1_400L)
        }
        runCatching {
            recognizer.startListening(intent)
        }.onFailure { error ->
            Log.w(TAG, "startListening failed: ${error.javaClass.simpleName}")
            stopVoiceListeningInternalOnMain()
            demoteForeground()
            updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
        }
    }

    private fun stopVoiceListening() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            stopVoiceListeningInternalOnMain()
        } else {
            mainHandler.post { stopVoiceListeningInternalOnMain() }
        }
    }

    private fun stopVoiceListeningInternalOnMain() {
        voiceListeningActive = false
        val current = carSpeechRecognizer
        carSpeechRecognizer = null
        if (current != null) {
            runCatching { current.cancel() }
            runCatching { current.destroy() }
        }
    }

    private fun skipQueue(delta: Int) {
        activeTaskJob?.cancel()
        activeTaskJob = scope.launch {
            when (activeQueueKind) {
                QueueKind.ALERTS -> {
                    val open = cachedAlerts.ifEmpty { loadOpenAlerts() }
                    if (open.isEmpty()) return@launch
                    val nextIdx = (activeQueueIndex + delta).mod(open.size)
                    activeQueueIndex = nextIdx
                    val item = open[nextIdx]
                    val script = CarAudioPolicy.buildAlertReadoutScript(item)
                    val title = item.sender.ifBlank { item.conversation }.ifBlank { "Alerta" }
                    speakInCar(title = title, subtitle = script, text = script)
                }
                QueueKind.RECORDINGS -> {
                    val recs = cachedRecordings.ifEmpty { loadRecordings() }
                    if (recs.isEmpty()) return@launch
                    val nextIdx = (activeQueueIndex + delta).mod(recs.size)
                    activeQueueIndex = nextIdx
                    playAudioRecording(recs[nextIdx])
                }
                QueueKind.NONE -> Unit
            }
        }
    }

    private fun pauseActivePlayback() {
        var playerToRelease: MediaPlayer? = null
        val pausedPos = synchronized(playerLock) {
            val player = mediaPlayer
            when {
                player != null && player.isPlaying -> {
                    runCatching { player.pause() }
                    player.currentPosition.toLong()
                }
                player != null -> {
                    // Still buffering in prepareAsync(): release so onPrepared never starts later.
                    mediaPlayer = null
                    playerToRelease = player
                    0L
                }
                else -> {
                    synchronized(ttsLock) {
                        activeUtteranceId = null
                        pendingUtterance = null
                        runCatching { tts?.stop() }
                    }
                    0L
                }
            }
        }
        playerToRelease?.let {
            runCatching { it.reset() }
            runCatching { it.release() }
        }
        updateState(PlaybackStateCompat.STATE_PAUSED, pausedPos)
        abandonAudioFocus()
        if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
    }

    private fun speakInCar(
        title: String,
        subtitle: String,
        text: String,
        coverArtRes: Int = R.drawable.ic_car_cover_brand,
    ) {
        if (destroyed) return
        stopAudioPlaybackLocked()
        val clean = CarAudioPolicy.cleanForCarTts(text)
        if (clean.isEmpty()) return
        currentCoverArtRes = coverArtRes
        lastSpokenTitle = title
        lastSpokenBody = clean

        setSessionMetadata(
            id = "idupi_tts",
            title = title,
            subtitle = CarAudioPolicy.cleanForCarTts(subtitle, maxChars = 140),
        )

        val queuedResult = synchronized(ttsLock) {
            if (destroyed) return
            val engine = tts
            if (engine == null || !ttsReady) {
                pendingUtterance = PendingSpeech(title, subtitle, clean)
                updateState(PlaybackStateCompat.STATE_BUFFERING, 0L)
                return
            }
            if (!requestCarAudioFocus(transientDuck = true)) {
                updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
                return
            }
            val utteranceId = "idupi-car-${utteranceCounter.getAndIncrement()}"
            activeUtteranceId = utteranceId
            promoteForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, title, "IDUPI en el auto")
            updateState(PlaybackStateCompat.STATE_PLAYING, 0L)
            val params = Bundle().apply {
                putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
            }
            runCatching {
                engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
            }.getOrDefault(TextToSpeech.ERROR)
        }
        if (queuedResult == TextToSpeech.ERROR) {
            synchronized(ttsLock) { activeUtteranceId = null }
            abandonAudioFocus()
            if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
            updateState(PlaybackStateCompat.STATE_ERROR, 0L)
        }
    }

    private fun playAudioRecording(entry: CarRecordingEntry) {
        if (destroyed) return
        stopAudioPlaybackLocked()
        if (!requestCarAudioFocus(transientDuck = false)) {
            updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
            return
        }
        val cleanTitle = entry.displayName.removeSuffix(".m4a")
        setSessionMetadata(
            id = "${CarAudioPolicy.ITEM_RECORDING_PREFIX}${entry.id}",
            title = cleanTitle,
            subtitle = entry.durationLabel.ifBlank { "Grabación de voz IDUPI" },
        )
        val player = MediaPlayer()
        try {
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            player.setDataSource(this, Uri.parse(entry.uriString))
            player.setOnPreparedListener { prepared ->
                val shouldStart = synchronized(playerLock) {
                    !destroyed && mediaPlayer === prepared
                }
                if (shouldStart) {
                    promoteForeground(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK, cleanTitle, "Grabación IDUPI")
                    runCatching { prepared.start() }
                    updateState(PlaybackStateCompat.STATE_PLAYING, 0L)
                } else {
                    runCatching { prepared.reset() }
                    runCatching { prepared.release() }
                }
            }
            player.setOnCompletionListener { completed ->
                val isCurrent = synchronized(playerLock) {
                    if (mediaPlayer === completed) {
                        mediaPlayer = null
                        true
                    } else {
                        false
                    }
                }
                runCatching { completed.reset() }
                runCatching { completed.release() }
                if (isCurrent) {
                    abandonAudioFocus()
                    if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
                    updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
                }
            }
            player.setOnErrorListener { errored, _, _ ->
                val isCurrent = synchronized(playerLock) {
                    if (mediaPlayer === errored) {
                        mediaPlayer = null
                        true
                    } else {
                        false
                    }
                }
                runCatching { errored.reset() }
                runCatching { errored.release() }
                if (isCurrent) {
                    abandonAudioFocus()
                    if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
                    updateState(PlaybackStateCompat.STATE_ERROR, 0L)
                }
                true
            }
            synchronized(playerLock) {
                if (destroyed) {
                    runCatching { player.release() }
                    return
                }
                mediaPlayer = player
            }
            updateState(PlaybackStateCompat.STATE_BUFFERING, 0L)
            player.prepareAsync()
        } catch (error: Throwable) {
            Log.w(TAG, "recording playback failed: ${error.javaClass.simpleName}")
            synchronized(playerLock) {
                if (mediaPlayer === player) mediaPlayer = null
            }
            runCatching { player.release() }
            abandonAudioFocus()
            if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
            updateState(PlaybackStateCompat.STATE_ERROR, 0L)
        }
    }

    private fun stopAudioPlaybackLocked() {
        synchronized(ttsLock) {
            activeUtteranceId = null
            pendingUtterance = null
            runCatching { tts?.stop() }
        }
        val player = synchronized(playerLock) {
            val current = mediaPlayer
            mediaPlayer = null
            current
        }
        if (player != null) {
            runCatching { if (player.isPlaying) player.stop() }
            runCatching { player.reset() }
            runCatching { player.release() }
        }
    }

    private fun requestCarAudioFocus(transientDuck: Boolean): Boolean = synchronized(focusLock) {
        focusRequest?.let { prior ->
            runCatching { audioManager.abandonAudioFocusRequest(prior) }
            focusRequest = null
        }
        val gain = if (transientDuck) {
            AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
        } else {
            AudioManager.AUDIOFOCUS_GAIN
        }
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val req = AudioFocusRequest.Builder(gain)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(audioFocusListener)
            .build()
        val granted = audioManager.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (granted) focusRequest = req
        granted
    }

    private fun abandonAudioFocus() = synchronized(focusLock) {
        focusRequest?.let { req ->
            runCatching { audioManager.abandonAudioFocusRequest(req) }
        }
        focusRequest = null
    }

    private fun initTts() {
        val created = TextToSpeech(this) { status ->
            if (status != TextToSpeech.SUCCESS) {
                Log.w(TAG, "car TTS init failed status=$status")
                synchronized(ttsLock) {
                    ttsReady = false
                    pendingUtterance = null
                }
                updateState(PlaybackStateCompat.STATE_ERROR, 0L)
                return@TextToSpeech
            }
            val queued = synchronized(ttsLock) {
                val engine = tts
                if (destroyed || engine == null) return@TextToSpeech
                val esLocale = Locale.forLanguageTag("es-419")
                val result = engine.setLanguage(esLocale)
                if (result == TextToSpeech.LANG_MISSING_DATA || result == TextToSpeech.LANG_NOT_SUPPORTED) {
                    engine.setLanguage(Locale.forLanguageTag("es-ES"))
                }
                engine.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        if (destroyed || utteranceId != activeUtteranceId) return
                        updateState(PlaybackStateCompat.STATE_PLAYING, 0L)
                    }

                    override fun onDone(utteranceId: String?) {
                        if (destroyed || utteranceId != activeUtteranceId) return
                        synchronized(ttsLock) {
                            if (utteranceId != activeUtteranceId) return
                            activeUtteranceId = null
                        }
                        abandonAudioFocus()
                        if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
                        updateState(PlaybackStateCompat.STATE_PAUSED, 0L)
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        handleTtsError(utteranceId)
                    }

                    override fun onError(utteranceId: String?, errorCode: Int) {
                        handleTtsError(utteranceId)
                    }
                })
                ttsReady = true
                val pending = pendingUtterance
                pendingUtterance = null
                pending
            }
            if (queued != null && !destroyed) {
                speakInCar(queued.title, queued.subtitle, queued.text)
            }
        }
        synchronized(ttsLock) {
            if (destroyed) {
                runCatching { created.shutdown() }
            } else {
                tts = created
            }
        }
    }

    private fun handleTtsError(utteranceId: String?) {
        if (destroyed || utteranceId != activeUtteranceId) return
        synchronized(ttsLock) {
            if (utteranceId != activeUtteranceId) return
            activeUtteranceId = null
        }
        abandonAudioFocus()
        if (!OfflineVoiceRecorder.isRecording.value) demoteForeground()
        updateState(PlaybackStateCompat.STATE_ERROR, 0L)
    }

    private fun ensureMediaChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(MEDIA_CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            MEDIA_CHANNEL_ID,
            "Audio de IDUPI en el auto",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Mantiene activa la reproducción o grabación de voz de IDUPI mientras conduces."
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun promoteForeground(serviceType: Int, title: String, subtitle: String) {
        if (destroyed) return
        val notification = NotificationCompat.Builder(this, MEDIA_CHANNEL_ID)
            .setSmallIcon(R.drawable.idupi_mark)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setSilent(true)
            .setOngoing(true)
            .build()
        runCatching {
            ServiceCompat.startForeground(
                this,
                MEDIA_FGS_NOTIFICATION_ID,
                notification,
                serviceType,
            )
            foregroundActive = true
        }.onFailure { error ->
            Log.w(TAG, "could not promote car service foreground: ${error.javaClass.simpleName}")
        }
    }

    private fun demoteForeground() {
        if (!foregroundActive) return
        foregroundActive = false
        runCatching {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        }
    }

    private fun observeLiveState() {
        scope.launch {
            OfflineVoiceRecorder.isRecording.collect {
                notifyChildrenChanged(CarAudioPolicy.ROOT_ID)
                notifyChildrenChanged(CarAudioPolicy.TAB_ASSISTANT)
            }
        }
        scope.launch {
            val notices = InboxLocalNoticesProvider.getOrNull() ?: return@launch
            notices.state.collect {
                notifyChildrenChanged(CarAudioPolicy.ROOT_ID)
                notifyChildrenChanged(CarAudioPolicy.TAB_ALERTS)
            }
        }
        scope.launch {
            CarAssistantCoordinator.lastAnswer.collect {
                notifyChildrenChanged(CarAudioPolicy.TAB_ASSISTANT)
            }
        }
    }

    private suspend fun loadOpenAlerts(): List<InboxItem> {
        val silenced = try {
            SettingsProvider.repository.inboxSettings.first().silencedConversations
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptySet()
        }
        val loaded = try {
            InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            emptyList()
        }
        val prioritized = CarAudioPolicy.prioritizeOpenAlerts(loaded, silenced)
        cachedRawAlerts = loaded
        cachedSilenced = silenced
        cachedAlerts = prioritized
        return prioritized
    }

    private fun loadRecordings(): List<CarRecordingEntry> {
        val out = mutableListOf<CarRecordingEntry>()
        val seenNames = mutableSetOf<String>()
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.RELATIVE_PATH,
        )
        val selection = "${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ? AND ${MediaStore.Audio.Media.IS_PENDING} = 0"
        val selectionArgs = arrayOf("%IDUPI-Grabaciones%")
        val sortOrder = "${MediaStore.Audio.Media.DATE_ADDED} DESC"
        runCatching {
            contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DISPLAY_NAME)
                val durCol = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                while (cursor.moveToNext() && out.size < 15) {
                    val rowId = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val durMs = cursor.getLong(durCol).coerceAtLeast(0L)
                    val secs = durMs / 1_000L
                    val durLabel = String.format(Locale.US, "%02d:%02d", secs / 60L, secs % 60L)
                    val uri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, rowId)
                    seenNames.add(name)
                    out += CarRecordingEntry(
                        id = rowId.toString(),
                        displayName = name,
                        durationLabel = durLabel,
                        uriString = uri.toString(),
                    )
                }
            }
        }

        // Also include recordings saved in app-private fallback storage if MediaStore insert was unavailable.
        if (out.size < 15) {
            runCatching {
                val fallbackDir = File(
                    getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: filesDir,
                    "IDUPI-Grabaciones",
                )
                fallbackDir.listFiles()
                    ?.filter { it.isFile && it.name.endsWith(".m4a") && it.length() > 0L && it.name !in seenNames }
                    ?.sortedByDescending { it.lastModified() }
                    ?.take(15 - out.size)
                    ?.forEach { file ->
                        out += CarRecordingEntry(
                            id = "file_${file.name.hashCode().toUInt().toString(16)}",
                            displayName = file.name,
                            durationLabel = "Grabación local",
                            uriString = Uri.fromFile(file).toString(),
                        )
                    }
            }
        }
        cachedRecordings = out
        return out
    }

    private fun buildLiveStatusScript(openAlertsCount: Int): String {
        val esLocale = Locale.forLanguageTag("es")
        val now = Date()
        val timeText = SimpleDateFormat("HH:mm", esLocale).format(now)
        val dateText = SimpleDateFormat("EEEE d 'de' MMMM", esLocale).format(now)
        val batteryIntent = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else null
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val aiState = OnDeviceAiProvider.getOrNull()?.state?.value
        val modelLabel = aiState?.takeIf { it.downloadedModels.isNotEmpty() }?.selectedModel?.shortLabel
        return CarAudioPolicy.buildStatusBriefingScript(
            timeText = timeText,
            dateText = dateText,
            batteryPct = pct,
            isCharging = charging,
            openAlertsCount = openAlertsCount,
            modelLabel = modelLabel,
            isRecording = OfflineVoiceRecorder.isRecording.value,
        )
    }

    private fun resourceUri(resId: Int): Uri = Uri.Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(resources.getResourcePackageName(resId))
        .appendPath(resources.getResourceTypeName(resId))
        .appendPath(resources.getResourceEntryName(resId))
        .build()

    private fun toMediaItem(node: CarBrowseNode): MediaBrowserCompat.MediaItem {
        // Android Auto tints root tab icons monochrome white using their alpha
        // mask; browsable root tabs therefore use transparent-background
        // silhouettes while playable grid/list items keep full-color tiles.
        val iconRes = if (node.browsable) tabIconResFor(node.iconKind) else iconResFor(node.iconKind)
        val extras = Bundle().apply {
            if (!node.groupTitle.isNullOrBlank()) {
                putString(
                    MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE,
                    node.groupTitle,
                )
            }
            if (node.browsable && node.preferGrid) {
                putInt(
                    MediaConstants.DESCRIPTION_EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                    MediaConstants.DESCRIPTION_EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
                )
            }
        }
        val desc = MediaDescriptionCompat.Builder()
            .setMediaId(node.id)
            .setTitle(node.title)
            .setSubtitle(node.subtitle)
            .setIconUri(resourceUri(iconRes))
            .setExtras(extras)
            .build()
        val flags = if (node.browsable) {
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE
        } else {
            MediaBrowserCompat.MediaItem.FLAG_PLAYABLE
        }
        return MediaBrowserCompat.MediaItem(desc, flags)
    }

    private fun setSessionMetadata(id: String, title: String, subtitle: String) {
        if (destroyed) return
        runCatching { mediaSession.setMetadata(buildMetadata(id, title, subtitle)) }
    }

    private fun buildMetadata(id: String, title: String, subtitle: String): MediaMetadataCompat {
        val iconUriStr = resourceUri(currentCoverArtRes).toString()
        return MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_MEDIA_ID, id)
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, subtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, subtitle)
            .putString(MediaMetadataCompat.METADATA_KEY_DISPLAY_ICON_URI, iconUriStr)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM_ART_URI, iconUriStr)
            .build()
    }

    private fun updateState(state: Int, positionMs: Long) {
        if (destroyed) return
        runCatching { mediaSession.setPlaybackState(buildPlaybackState(state, positionMs)) }
    }

    private fun buildPlaybackState(state: Int, positionMs: Long): PlaybackStateCompat {
        val recording = OfflineVoiceRecorder.isRecording.value
        return PlaybackStateCompat.Builder()
            .setActions(
                PlaybackStateCompat.ACTION_PLAY or
                    PlaybackStateCompat.ACTION_PAUSE or
                    PlaybackStateCompat.ACTION_PLAY_PAUSE or
                    PlaybackStateCompat.ACTION_STOP or
                    PlaybackStateCompat.ACTION_PLAY_FROM_MEDIA_ID or
                    PlaybackStateCompat.ACTION_PLAY_FROM_SEARCH or
                    PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                    PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS,
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_CUSTOM_LISTEN,
                    "Hablar con IDUPI",
                    R.drawable.ic_car_action_mic,
                ).build(),
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_CUSTOM_BRIEFING,
                    "Resumen IA",
                    R.drawable.ic_car_tab_alerts,
                ).build(),
            )
            .addCustomAction(
                PlaybackStateCompat.CustomAction.Builder(
                    ACTION_CUSTOM_RECORD,
                    if (recording) "Detener grabación" else "Grabar nota",
                    if (recording) R.drawable.ic_car_action_stop else R.drawable.ic_car_action_record,
                ).build(),
            )
            .setState(state, positionMs, 1f)
            .build()
    }

    companion object {
        private const val TAG = "IdupiCarMedia"
        private const val MEDIA_CHANNEL_ID = "idupi_android_auto_audio"
        private const val MEDIA_FGS_NOTIFICATION_ID = 94_199

        /** Service action launched by AssistEntryActivity while driving. */
        const val ACTION_START_VOICE_LISTEN = "com.idupi.app.car.ACTION_START_VOICE_LISTEN"

        /** Android Auto Now Playing direct one-tap custom transport actions. */
        const val ACTION_CUSTOM_LISTEN = "com.idupi.app.car.CUSTOM_LISTEN"
        const val ACTION_CUSTOM_BRIEFING = "com.idupi.app.car.CUSTOM_BRIEFING"
        const val ACTION_CUSTOM_RECORD = "com.idupi.app.car.CUSTOM_RECORD"

        /**
         * Maps Android Auto root browse tabs to transparent-background monochrome
         * silhouettes so Gearhead's tab tinting renders crisp icons instead of
         * solid white squares.
         */
        internal fun tabIconResFor(kind: CarIconKind): Int = when (kind) {
            CarIconKind.ALERTS -> R.drawable.ic_car_tab_alerts
            CarIconKind.ASSISTANT -> R.drawable.ic_car_tab_assistant
            CarIconKind.RECORDINGS -> R.drawable.ic_car_tab_recordings
            CarIconKind.MIC -> R.drawable.ic_car_action_mic
            CarIconKind.STOP -> R.drawable.ic_car_action_stop
            else -> R.drawable.ic_car_tab_assistant
        }

        /** Maps each Android Auto playable item kind to its dedicated high-contrast squircle tile. */
        internal fun iconResFor(kind: CarIconKind): Int = when (kind) {
            CarIconKind.ALERTS -> R.drawable.ic_car_alerts
            CarIconKind.ASSISTANT -> R.drawable.ic_car_assistant
            CarIconKind.RECORDINGS -> R.drawable.ic_car_recordings
            CarIconKind.PLAY -> R.drawable.ic_car_play
            CarIconKind.MIC -> R.drawable.ic_car_mic
            CarIconKind.STOP -> R.drawable.ic_car_stop
            CarIconKind.NOTES -> R.drawable.ic_car_notes
            CarIconKind.STATUS -> R.drawable.ic_car_status
        }
    }
}
