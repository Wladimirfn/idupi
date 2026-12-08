package com.idupi.app.ui.iducar

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.idupi.app.data.car.CarAlertGroup
import com.idupi.app.data.car.CarAudioPolicy
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class CockpitVoiceState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
}

/**
 * R9d: one open reply session. The stage tells the host what the next captured
 * utterance means; [suggestion] and [pendingText] carry only what the dialog
 * needs, never a log line.
 */
internal data class PendingVoiceReply(
    val conversationKey: String,
    val senderLabel: String,
    val group: CarAlertGroup,
    val stage: IduCarReplyStage = IduCarReplyStage.DICTATE,
    val suggestion: String = "",
    val pendingText: String = "",
    val attempt: Int = 0,
    /** True when the dialog followed a read-aloud; finishing without a send dismisses the alert. */
    val dismissOnEnd: Boolean = false,
)

/**
 * Self-contained voice input ([SpeechRecognizer]) and Spanish TTS controller
 * with transient audio-focus ducking for [IduCarActivity].
 */
internal class IduCarVoiceController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onStatusBanner: (String) -> Unit,
    private val onSpokenPrompt: (String) -> Unit,
    private val onSpokenReply: (PendingVoiceReply, String) -> Unit,
) {
    private val _voiceState = MutableStateFlow(CockpitVoiceState.IDLE)
    val voiceState: StateFlow<CockpitVoiceState> = _voiceState.asStateFlow()

    private val _liveTranscript = MutableStateFlow("")
    val liveTranscript: StateFlow<String> = _liveTranscript.asStateFlow()

    private val _pendingReply = MutableStateFlow<PendingVoiceReply?>(null)
    val pendingReply: StateFlow<PendingVoiceReply?> = _pendingReply.asStateFlow()

    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile private var pendingSpeech: String? = null
    @Volatile private var pendingCompletion: (() -> Unit)? = null
    @Volatile private var activeUtteranceId: String? = null
    @Volatile private var audioFocusRequest: AudioFocusRequest? = null
    private val completionActions = mutableMapOf<String, () -> Unit>()

    fun initTts() {
        tts = TextToSpeech(context) { status ->
            if (status != TextToSpeech.SUCCESS) return@TextToSpeech
            val engine = tts ?: return@TextToSpeech
            val res = engine.setLanguage(Locale.forLanguageTag("es-419"))
            if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
                engine.setLanguage(Locale.forLanguageTag("es-ES"))
            }
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) {
                    if (utteranceId == activeUtteranceId) {
                        _voiceState.value = CockpitVoiceState.SPEAKING
                    }
                }

                override fun onDone(utteranceId: String?) {
                    consumeCompletion(utteranceId, IduCarUtteranceOutcome.COMPLETED)
                    finishSpeech(utteranceId)
                }

                override fun onStop(utteranceId: String?, interrupted: Boolean) {
                    consumeCompletion(utteranceId, IduCarUtteranceOutcome.STOPPED)
                    finishSpeech(utteranceId)
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    consumeCompletion(utteranceId, IduCarUtteranceOutcome.ERROR)
                    finishSpeech(utteranceId)
                }
            })
            ttsReady = true
            val queued = pendingSpeech
            val queuedCompletion = pendingCompletion
            pendingSpeech = null
            pendingCompletion = null
            if (!queued.isNullOrBlank()) speak(queued, onDone = queuedCompletion)
        }
    }

    fun setPendingReply(reply: PendingVoiceReply?) {
        _pendingReply.value = reply
    }

    fun setThinking() {
        _voiceState.value = CockpitVoiceState.THINKING
    }

    fun setIdle() {
        _voiceState.value = CockpitVoiceState.IDLE
    }

    fun startListening(reply: PendingVoiceReply?) {
        stopSpeaking()
        stopListening()
        _pendingReply.value = reply

        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            onStatusBanner("No hay servicio de reconocimiento de voz disponible en este equipo.")
            return
        }

        val recognizer = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull()
        if (recognizer == null) {
            onStatusBanner("No se pudo abrir el micrófono.")
            return
        }

        speechRecognizer = recognizer
        _liveTranscript.value = ""
        _voiceState.value = CockpitVoiceState.LISTENING
        // Pause/duck cabin music before opening the mic so speech recognition hears the driver.
        requestAudioFocus(exclusive = true)
        onStatusBanner(
            when {
                reply == null -> "Escuchando… habla ahora."
                reply.stage == IduCarReplyStage.OFFER -> "Escuchando tu elección…"
                reply.stage == IduCarReplyStage.CONFIRM -> "Escuchando tu confirmación…"
                else -> "Dicta tu respuesta para ${reply.senderLabel}…"
            }
        )
        playListenCue()

        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() {
                if (_voiceState.value == CockpitVoiceState.LISTENING) {
                    _voiceState.value = CockpitVoiceState.THINKING
                }
            }

            override fun onError(error: Int) {
                val hadTarget = _pendingReply.value
                stopListening()
                _pendingReply.value = null
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "No escuché nada. Inténtalo de nuevo."
                    SpeechRecognizer.ERROR_AUDIO -> "El micrófono está ocupado en este momento."
                    else -> "No pude escuchar bien (código $error)."
                }
                onStatusBanner(msg)
                if (hadTarget != null) speak(msg)
            }

            override fun onResults(results: Bundle?) {
                val spoken = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                val target = _pendingReply.value
                stopListening()
                _pendingReply.value = null
                if (spoken.isEmpty()) {
                    onStatusBanner("No entendí el audio. Inténtalo otra vez.")
                    return
                }
                _liveTranscript.value = spoken
                if (target != null) {
                    onSpokenReply(target, spoken)
                } else {
                    onSpokenPrompt(spoken)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) _liveTranscript.value = partial
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-CL")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "es-419")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_800L)
        }
        runCatching { recognizer.startListening(intent) }.onFailure {
            stopListening()
            onStatusBanner("No se pudo iniciar la escucha.")
        }
    }

    fun stopListening(releaseFocus: Boolean = true) {
        val current = speechRecognizer
        speechRecognizer = null
        if (current != null) {
            runCatching { current.cancel() }
            runCatching { current.destroy() }
        }
        if (releaseFocus && _voiceState.value != CockpitVoiceState.SPEAKING) {
            abandonAudioFocus()
        }
        if (_voiceState.value == CockpitVoiceState.LISTENING) {
            _voiceState.value = CockpitVoiceState.IDLE
        }
    }

    fun speak(
        rawText: String,
        forceStopListening: Boolean = false,
        onDone: (() -> Unit)? = null,
    ) {
        // Never talk over an open microphone unless explicitly forced, preventing self-echo loops.
        if (_voiceState.value == CockpitVoiceState.LISTENING) {
            if (!forceStopListening) return
            stopListening(releaseFocus = false)
        }
        val clean = CarAudioPolicy.cleanForCarTts(rawText, maxChars = 600)
        if (clean.isBlank()) return
        if (!ttsReady) {
            pendingSpeech = clean
            pendingCompletion = onDone
            return
        }
        requestAudioFocus(exclusive = false)
        val id = "iducar-${UUID.randomUUID()}"
        activeUtteranceId = id
        // QUEUE_FLUSH interrupts the previous utterance; its completion must
        // never dismiss an alert.
        synchronized(completionActions) {
            completionActions.clear()
            if (onDone != null) completionActions[id] = onDone
        }
        _voiceState.value = CockpitVoiceState.SPEAKING
        runCatching { tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, null, id) }
    }

    fun stopSpeaking() {
        activeUtteranceId = null
        runCatching { tts?.stop() }
        synchronized(completionActions) { completionActions.clear() }
        pendingCompletion = null
        abandonAudioFocus()
        if (_voiceState.value == CockpitVoiceState.SPEAKING) {
            _voiceState.value = CockpitVoiceState.IDLE
        }
    }

    fun release() {
        ttsReady = false
        pendingSpeech = null
        pendingCompletion = null
        stopListening(releaseFocus = true)
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
        abandonAudioFocus()
    }

    private fun consumeCompletion(utteranceId: String?, outcome: IduCarUtteranceOutcome) {
        val action = utteranceId?.let { id ->
            synchronized(completionActions) { completionActions.remove(id) }
        } ?: return
        if (IduCarUtterancePolicy.shouldDismiss(outcome)) {
            runCatching { action() }
        }
    }

    private fun finishSpeech(utteranceId: String?) {
        if (utteranceId != activeUtteranceId) return
        activeUtteranceId = null
        abandonAudioFocus()
        if (_voiceState.value == CockpitVoiceState.SPEAKING) {
            _voiceState.value = CockpitVoiceState.IDLE
        }
    }

    private fun requestAudioFocus(exclusive: Boolean) {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            abandonAudioFocus()
            val gain = if (exclusive) {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            } else {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            }
            val req = AudioFocusRequest.Builder(gain)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .build()
            audioFocusRequest = req
            runCatching { audioManager.requestAudioFocus(req) }
        }
    }

    private fun abandonAudioFocus() {
        val audioManager = context.getSystemService(AudioManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val current = audioFocusRequest
            audioFocusRequest = null
            current?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
        }
    }

    private fun playListenCue() {
        scope.launch {
            val tone = runCatching { ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60) }.getOrNull()
                ?: return@launch
            try {
                runCatching { tone.startTone(ToneGenerator.TONE_PROP_BEEP, 120) }
                delay(220)
            } finally {
                runCatching { tone.release() }
            }
        }
    }
}
