package com.idupi.app.data.inbox.ai

import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.MessageCallback
import com.google.ai.edge.litertlm.ResponseCallback
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.Session
import com.google.ai.edge.litertlm.SessionConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.idupi.app.domain.model.InboxItem
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Local LLM inference adapter over Google AI Edge LiteRT-LM (`litertlm-android`).
 *
 * - Prefers [Backend.GPU] (OpenCL/Adreno/Mali) and automatically falls back to
 *   [Backend.CPU] if a device driver rejects GPU initialization.
 * - Uses the direct JNI [MessageCallback] overload wrapped in
 *   [suspendCancellableCoroutine] instead of LiteRT's Flow overload. This both
 *   avoids a Kotlin 2.2 `SendChannel.close$default` ABI mismatch inside
 *   `litertlm-android:0.16.1`'s `onDone()` and wires immediate `cancelProcess()`
 *   cancellation safety before `Conversation.close()` executes.
 * - Caps generation with `maxOutputToken` and disables thinking via
 *   [ThinkingConfig] on Qwen3 presets so GPU replies complete in a few seconds.
 * - Automatically unloads the resident native [Engine] after [IDLE_UNLOAD_MS]
 *   of inactivity so IDUPI does not hold 600 MB–1.6 GB of RAM while idle.
 */
internal class LiteRtOnDeviceAiClient(
    private val cacheDirProvider: (OnDeviceAiModelPreset) -> File,
) {
    private val inferenceMutex = Mutex()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var loadedEngine: Engine? = null

    @Volatile
    private var loadedPreset: OnDeviceAiModelPreset? = null

    @Volatile
    private var activeBackend: OnDeviceAiEngineKind = OnDeviceAiEngineKind.NONE

    private val gpuUnsupportedPresets = mutableSetOf<OnDeviceAiModelPreset>()

    @Volatile
    private var idleUnloadJob: Job? = null

    fun currentEngineKind(): OnDeviceAiEngineKind = activeBackend

    suspend fun analyzeConversation(
        preset: OnDeviceAiModelPreset,
        modelFile: File,
        conversation: String,
        appLabel: String,
        isGroup: Boolean,
        isChat: Boolean,
        messages: List<InboxItem>,
    ): OnDeviceAnalysisResult? {
        if (!modelFile.isFile || messages.isEmpty()) return null

        val prompt = OnDeviceSummaryPolicy.buildSpanishPrompt(
            conversation = conversation,
            appLabel = appLabel,
            isGroup = isGroup,
            isChat = isChat,
            messages = messages,
            disableThinking = preset.promptFamily == OnDevicePromptFamily.QWEN_CHATML && preset.disableThinking,
        )
        val raw = generateText(
            preset = preset,
            modelFile = modelFile,
            systemInstruction = SUMMARY_SYSTEM_INSTRUCTION,
            prompt = prompt,
            maxOutputTokens = OnDeviceSummaryPolicy.SUMMARY_MAX_OUTPUT_TOKENS,
        ) ?: return null
        return OnDeviceSummaryPolicy.parseResponse(raw, isChat = isChat)
    }

    suspend fun answerOfflinePrompt(
        preset: OnDeviceAiModelPreset,
        modelFile: File,
        userPrompt: String,
        recentAlertsContext: String? = null,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        compactedSummary: String? = null,
        memoryContext: String? = null,
        allowDeviceActions: Boolean = true,
        extraSystemInstruction: String? = null,
    ): String? {
        if (!modelFile.isFile || userPrompt.isBlank()) return null

        val useQwenNoThink = preset.promptFamily == OnDevicePromptFamily.QWEN_CHATML && preset.disableThinking
        val useActionMode = allowDeviceActions && recentAlertsContext.isNullOrBlank()
        val nowLabel = OnDeviceSummaryPolicy.formatCurrentDateTimeLabel()
        val systemInstruction: String
        val prompt: String
        val effectiveHistory: List<Pair<String, String>>
        if (useActionMode) {
            // Security boundary: omit prior turns & compacted summaries in action mode
            // so untrusted alert-Q&A answers from earlier turns can never indirectly
            // trigger allowlisted device actions on a subsequent turn.
            systemInstruction = withExtraInstruction(
                OFFLINE_CHAT_SYSTEM_INSTRUCTION,
                extraSystemInstruction,
            )
            prompt = OnDeviceSummaryPolicy.buildOfflineChatPrompt(
                userPrompt = userPrompt,
                recentAlertsContext = null,
                nowLabel = nowLabel,
                compactedSummary = null,
                memoryContext = memoryContext,
                disableThinking = useQwenNoThink,
            )
            effectiveHistory = emptyList()
        } else {
            // Keep chronology strictly ordered: System (clock + memory + older compacted
            // summary) -> recent verbatim conversationHistory -> current user prompt.
            systemInstruction = withExtraInstruction(
                OnDeviceSummaryPolicy.buildOfflineSystemContext(
                    baseInstruction = OFFLINE_CONVERSATION_SYSTEM_INSTRUCTION,
                    nowLabel = nowLabel,
                    memoryContext = memoryContext,
                    compactedSummary = compactedSummary,
                ),
                extraSystemInstruction,
            )
            prompt = OnDeviceSummaryPolicy.buildConversationalOfflinePrompt(
                userPrompt = userPrompt,
                recentAlertsContext = recentAlertsContext,
                nowLabel = null,
                compactedSummary = null,
                memoryContext = null,
                disableThinking = useQwenNoThink,
            )
            effectiveHistory = conversationHistory
        }
        val raw = generateText(
            preset = preset,
            modelFile = modelFile,
            systemInstruction = systemInstruction,
            prompt = prompt,
            maxOutputTokens = if (useActionMode) {
                OnDeviceSummaryPolicy.CHAT_MAX_OUTPUT_TOKENS
            } else {
                OnDeviceSummaryPolicy.CONVERSATION_MAX_OUTPUT_TOKENS
            },
            historyTurns = effectiveHistory,
            temperature = if (useActionMode) 0.2 else 0.55,
            topP = if (useActionMode) 0.9 else 0.92,
            topK = if (useActionMode) 20 else 40,
        ) ?: return null
        return OnDeviceSummaryPolicy.sanitizeOfflineReply(raw)
    }

    /** Appends the car route directive (or any caller line) to the base system text. */
    private fun withExtraInstruction(base: String, extra: String?): String {
        val line = extra?.trim().orEmpty()
        return if (line.isEmpty()) base else "$base\n$line"
    }

    private suspend fun generateText(
        preset: OnDeviceAiModelPreset,
        modelFile: File,
        systemInstruction: String,
        prompt: String,
        maxOutputTokens: Int,
        historyTurns: List<Pair<String, String>> = emptyList(),
        temperature: Double = 0.2,
        topP: Double = 0.9,
        topK: Int = 20,
    ): String? = withContext(Dispatchers.IO) {
        if (!modelFile.isFile || prompt.isBlank()) return@withContext null

        val wasCold = loadedEngine == null || loadedPreset != preset
        val timeoutMs = if (wasCold) {
            OnDeviceSummaryPolicy.COLD_INFERENCE_TIMEOUT_MS
        } else {
            OnDeviceSummaryPolicy.INFERENCE_TIMEOUT_MS
        }

        withTimeoutOrNull(timeoutMs) {
            inferenceMutex.withLock {
                idleUnloadJob?.cancel()
                idleUnloadJob = null
                var timedOut = false
                try {
                    val engine = ensureEngineLocked(preset, modelFile) ?: return@withLock null
                    runInferenceLocked(
                        engine = engine,
                        preset = preset,
                        systemInstruction = systemInstruction,
                        prompt = prompt,
                        maxOutputTokens = maxOutputTokens,
                        historyTurns = historyTurns,
                        temperature = temperature,
                        topP = topP,
                        topK = topK,
                    )
                } catch (timeout: TimeoutCancellationException) {
                    timedOut = true
                    // Drop potentially wedged native state after a timeout.
                    closeEngineLocked()
                    throw timeout
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Log.w(TAG, "LiteRT-LM inference failed: ${error.javaClass.simpleName}")
                    // Drop potentially wedged native state so the next run starts clean.
                    closeEngineLocked()
                    null
                } finally {
                    if (!timedOut && loadedEngine != null) {
                        scheduleIdleUnloadLocked()
                    }
                }
            }
        } ?: run {
            Log.w(TAG, "LiteRT-LM inference timed out (${timeoutMs}ms)")
            null
        }
    }

    private suspend fun runInferenceLocked(
        engine: Engine,
        preset: OnDeviceAiModelPreset,
        systemInstruction: String,
        prompt: String,
        maxOutputTokens: Int,
        historyTurns: List<Pair<String, String>>,
        temperature: Double,
        topP: Double,
        topK: Int,
    ): String? {
        val cleanSystem = sanitizeChatMlDelimiters(systemInstruction).trim()
        val cleanPrompt = sanitizeChatMlDelimiters(prompt).trim()
        if (cleanPrompt.isEmpty()) return null

        val cleanHistory = sanitizeHistoryTurns(historyTurns)
        val sampler = SamplerConfig(
            topK = topK,
            topP = topP,
            temperature = temperature,
        )
        val conversation = openVerifiedConversationLocked(
            engine = engine,
            preset = preset,
            sampler = sampler,
            cleanSystem = cleanSystem,
            cleanPrompt = cleanPrompt,
            cleanHistory = cleanHistory,
            maxOutputTokens = maxOutputTokens,
        )
        if (conversation != null) {
            return try {
                trimAtStopToken(collectWithCallback(conversation, cleanPrompt))
            } finally {
                // collectWithCallback already joined cancelProcess() and waited
                // out the native terminal callback, so this close cannot race
                // the callback thread anymore.
                runCatching { conversation.close() }
            }
        }

        val rawSessionPrompt = buildRawSessionPrompt(
            promptFamily = preset.promptFamily,
            systemInstruction = cleanSystem,
            userPrompt = cleanPrompt,
            disableThinking = preset.disableThinking,
            historyTurns = cleanHistory,
        )
        val session = engine.createSession(SessionConfig(samplerConfig = sampler))
        return try {
            trimAtStopToken(collectWithSession(session, rawSessionPrompt, maxOutputTokens))
        } finally {
            // Same ordering guarantee as the Conversation branch above.
            runCatching { session.close() }
        }
    }

    /**
     * Workaround for litertlm-android:0.16.1 + Qwen2.5/Qwen3 Jinja bug:
     * `Message.toJson()` always serializes `content` as an array of parts
     * (`[{"type":"text","text":"..."}]`), while Qwen's embedded template checks
     * `content is string`, silently dropping both `systemInstruction` and user
     * text and leaving Qwen to answer an empty prompt in English.
     *
     * Overrides the Jinja template to handle both strings and part arrays and
     * verifies the rendered preface + user message at runtime. Returns null
     * (closing the conversation cleanly) if verification fails so the caller
     * falls back to raw ChatML over `Engine.createSession()`.
     */
    @OptIn(ExperimentalApi::class)
    private fun openVerifiedConversationLocked(
        engine: Engine,
        preset: OnDeviceAiModelPreset,
        sampler: SamplerConfig,
        cleanSystem: String,
        cleanPrompt: String,
        cleanHistory: List<Pair<String, String>>,
        maxOutputTokens: Int,
    ): Conversation? {
        val initialMessages = buildList {
            for ((userText, assistantText) in cleanHistory) {
                add(Message.user(userText))
                add(Message.model(assistantText))
            }
        }
        val config = ConversationConfig(
            systemInstruction = Contents.of(cleanSystem),
            initialMessages = initialMessages,
            samplerConfig = sampler,
            maxOutputToken = maxOutputTokens,
            thinkingConfig = if (preset.disableThinking) {
                ThinkingConfig(enableThinking = false)
            } else {
                null
            },
        )
        val previousTemplate = ExperimentalFlags.overwritePromptTemplate
        val conversationAttempt = try {
            if (preset.promptFamily == OnDevicePromptFamily.QWEN_CHATML) {
                ExperimentalFlags.overwritePromptTemplate = qwenChatMlTemplate(preset.disableThinking)
            } else {
                // Gemma 4 ships a native sequence-aware Jinja template (`<|turn>...<turn|>`).
                ExperimentalFlags.overwritePromptTemplate = null
            }
            runCatching { engine.createConversation(config) }
        } finally {
            ExperimentalFlags.overwritePromptTemplate = previousTemplate
        }

        val conversation = conversationAttempt.getOrNull()
        if (conversation == null) {
            Log.w(
                TAG,
                "LiteRT conversation override init failed " +
                    "(${conversationAttempt.exceptionOrNull()?.javaClass?.simpleName}); falling back to Session",
            )
            return null
        }

        val renderedPreface = runCatching { conversation.renderPrefaceIntoString() }.getOrNull()
        val renderedMessage = runCatching {
            conversation.renderMessageIntoString(Message.user(cleanPrompt))
        }.getOrNull()
        val valid = isRenderedPromptValid(
            renderedPreface = renderedPreface,
            renderedMessage = renderedMessage,
            systemInstruction = cleanSystem,
            userPrompt = cleanPrompt,
            promptFamily = preset.promptFamily,
        )
        Log.i(
            TAG,
            "LiteRT prompt check (${preset.id}): mode=${if (valid) "conversation" else "session-fallback"} " +
                "historyTurns=${cleanHistory.size} hasMem=${cleanSystem.contains("Memoria guardada del usuario")} " +
                "prefaceLen=${renderedPreface?.length ?: -1} msgLen=${renderedMessage?.length ?: -1}",
        )
        if (!valid) {
            runCatching { conversation.close() }
            return null
        }
        return conversation
    }

    /**
     * Schedules a single native `cancelProcess()` on the IO scope using LAZY start
     * so the `Job` reference is always visible to `finally { join() }` before the
     * native cancel begins — preventing both Main-thread JNI stalls and UAF races
     * with `Conversation.close()` / `Session.close()`.
     */
    private fun scheduleNativeCancel(
        cancelJobRef: AtomicReference<Job?>,
        block: () -> Unit,
    ) {
        val job = lifecycleScope.launch(start = CoroutineStart.LAZY) {
            runCatching { block() }
        }
        if (cancelJobRef.compareAndSet(null, job)) {
            job.start()
        } else {
            job.cancel()
        }
    }

    private suspend fun collectWithCallback(
        conversationSession: Conversation,
        prompt: String,
    ): String {
        val gate = LiteRtCloseGate()
        val cancelJobRef = AtomicReference<Job?>(null)
        return try {
            suspendCancellableCoroutine { continuation ->
                val output = StringBuilder()
                val outputLock = Any()
                val finished = AtomicBoolean(false)

                continuation.invokeOnCancellation {
                    gate.requestCancel()
                    finished.set(true)
                    scheduleNativeCancel(cancelJobRef) { conversationSession.cancelProcess() }
                }

                val callback = object : MessageCallback {
                    override fun onMessage(message: Message) {
                        if (!gate.callbacksAllowed() || finished.get()) return
                        val chunk = runCatching { message.toString() }.getOrDefault("")
                        if (chunk.isNotEmpty()) {
                            synchronized(outputLock) {
                                output.append(chunk)
                            }
                        }
                    }

                    override fun onDone() {
                        gate.onTerminalCallback()
                        if (!gate.callbacksAllowed()) return
                        if (!finished.compareAndSet(false, true)) return
                        val text = synchronized(outputLock) { output.toString() }
                        if (continuation.isActive) {
                            continuation.resume(text)
                        }
                    }

                    override fun onError(throwable: Throwable) {
                        gate.onTerminalCallback()
                        if (!gate.callbacksAllowed()) return
                        if (!finished.compareAndSet(false, true)) return
                        if (continuation.isActive) {
                            continuation.resumeWithException(throwable)
                        }
                    }
                }

                try {
                    conversationSession.sendMessageAsync(prompt, callback)
                } catch (error: Throwable) {
                    if (finished.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
            }
        } finally {
            withContext(NonCancellable) {
                settleNativeCall(cancelJobRef, gate)
            }
        }
    }

    private suspend fun collectWithSession(
        session: Session,
        rawPrompt: String,
        maxOutputTokens: Int,
    ): String {
        val gate = LiteRtCloseGate()
        val cancelJobRef = AtomicReference<Job?>(null)
        return try {
            suspendCancellableCoroutine { continuation ->
                val output = StringBuilder()
                val outputLock = Any()
                val finished = AtomicBoolean(false)
                val earlyStopRequested = AtomicBoolean(false)
                val maxChars = (maxOutputTokens * SESSION_CHARS_PER_TOKEN).coerceAtLeast(MIN_SESSION_MAX_CHARS)

                continuation.invokeOnCancellation {
                    gate.requestCancel()
                    finished.set(true)
                    scheduleNativeCancel(cancelJobRef) { session.cancelProcess() }
                }

                val callback = object : ResponseCallback {
                    override fun onNext(response: String) {
                        if (!gate.callbacksAllowed() || finished.get() || earlyStopRequested.get() || response.isEmpty()) {
                            return
                        }
                        val shouldStop = synchronized(outputLock) {
                            output.append(response)
                            STOP_TOKENS.any { output.indexOf(it) >= 0 } || output.length >= maxChars
                        }
                        if (shouldStop && earlyStopRequested.compareAndSet(false, true)) {
                            scheduleNativeCancel(cancelJobRef) {
                                if (!finished.get()) {
                                    session.cancelProcess()
                                }
                            }
                        }
                    }

                    override fun onDone() {
                        gate.onTerminalCallback()
                        if (!gate.callbacksAllowed()) return
                        if (!finished.compareAndSet(false, true)) return
                        val text = synchronized(outputLock) { output.toString() }
                        if (continuation.isActive) {
                            continuation.resume(text)
                        }
                    }

                    override fun onError(throwable: Throwable) {
                        gate.onTerminalCallback()
                        if (!gate.callbacksAllowed()) return
                        if (!finished.compareAndSet(false, true)) return
                        val collected = synchronized(outputLock) { output.toString() }
                        if (continuation.isActive) {
                            if (earlyStopRequested.get() && collected.isNotBlank()) {
                                continuation.resume(collected)
                            } else {
                                continuation.resumeWithException(throwable)
                            }
                        }
                    }
                }

                try {
                    session.generateContentStream(listOf(InputData.Text(rawPrompt)), callback)
                } catch (error: Throwable) {
                    if (finished.compareAndSet(false, true) && continuation.isActive) {
                        continuation.resumeWithException(error)
                    }
                }
            }
        } finally {
            // Guarantee any async cancelProcess() completes and the native
            // callback reaches onDone/onError (or the bounded grace expires)
            // before Session.close() deletes the handle.
            withContext(NonCancellable) {
                settleNativeCall(cancelJobRef, gate)
            }
        }
    }

    /**
     * Joins the async `cancelProcess()` and gives the native callback a bounded
     * grace to reach `onDone`/`onError` before the caller closes the handle.
     * Runs under [NonCancellable] so a cancelled coroutine never skips it.
     */
    private suspend fun settleNativeCall(
        cancelJobRef: AtomicReference<Job?>,
        gate: LiteRtCloseGate,
    ) {
        val cancelJob = cancelJobRef.get()
        cancelJob?.join()
        if (cancelJob != null && !gate.awaitTerminal(LiteRtCloseGate.DEFAULT_TIMEOUT_MS)) {
            Log.w(
                TAG,
                "LiteRT-LM native callback still silent ${LiteRtCloseGate.DEFAULT_TIMEOUT_MS}ms " +
                    "after cancel; closing the handle anyway",
            )
        }
        gate.markClosed()
    }

    suspend fun unload() = withContext(Dispatchers.IO) {
        inferenceMutex.withLock {
            idleUnloadJob?.cancel()
            idleUnloadJob = null
            closeEngineLocked()
        }
    }

    private fun ensureEngineLocked(preset: OnDeviceAiModelPreset, modelFile: File): Engine? {
        val existing = loadedEngine
        if (existing != null && loadedPreset == preset) return existing
        closeEngineLocked()

        val cachePath = runCatching { cacheDirProvider(preset).apply { mkdirs() }.absolutePath }.getOrNull()

        // Try GPU acceleration first (Adreno/Mali OpenCL), unless this preset already rejected GPU.
        if (preset !in gpuUnsupportedPresets) {
            val gpuAttempt = tryInitializeEngine(
                modelPath = modelFile.absolutePath,
                backend = Backend.GPU(),
                cachePath = cachePath,
            )
            gpuAttempt.getOrNull()?.let { engine ->
                loadedEngine = engine
                loadedPreset = preset
                activeBackend = OnDeviceAiEngineKind.LITERT_GPU
                Log.i(TAG, "LiteRT-LM initialized on GPU for ${preset.id}")
                return engine
            }
            gpuUnsupportedPresets += preset
            Log.w(
                TAG,
                "LiteRT-LM GPU init failed for ${preset.id} (${gpuAttempt.exceptionOrNull()?.javaClass?.simpleName}); falling back to CPU",
            )
        }

        val cpuAttempt = tryInitializeEngine(
            modelPath = modelFile.absolutePath,
            backend = Backend.CPU(),
            cachePath = cachePath,
        )
        cpuAttempt.getOrNull()?.let { engine ->
            loadedEngine = engine
            loadedPreset = preset
            activeBackend = OnDeviceAiEngineKind.LITERT_CPU
            Log.i(TAG, "LiteRT-LM initialized on CPU for ${preset.id}")
            return engine
        }
        Log.w(
            TAG,
            "LiteRT-LM CPU init failed: ${cpuAttempt.exceptionOrNull()?.javaClass?.simpleName}",
        )
        return null
    }

    private fun tryInitializeEngine(
        modelPath: String,
        backend: Backend,
        cachePath: String?,
    ): Result<Engine> = runCatching {
        val engine = Engine(
            EngineConfig(
                modelPath = modelPath,
                backend = backend,
                cacheDir = cachePath,
            ),
        )
        try {
            engine.initialize()
            engine
        } catch (error: Throwable) {
            runCatching { engine.close() }
            throw error
        }
    }

    private fun closeEngineLocked() {
        val engine = loadedEngine ?: return
        loadedEngine = null
        loadedPreset = null
        runCatching { engine.close() }
    }

    private fun scheduleIdleUnloadLocked() {
        idleUnloadJob?.cancel()
        idleUnloadJob = lifecycleScope.launch {
            delay(IDLE_UNLOAD_MS)
            inferenceMutex.withLock {
                closeEngineLocked()
            }
        }
    }

    companion object {
        private const val TAG = "IdupiLiteRtAi"
        private const val IDLE_UNLOAD_MS = 120_000L
        private const val SESSION_CHARS_PER_TOKEN = 6
        private const val MIN_SESSION_MAX_CHARS = 320
        private const val PROMPT_PROBE_CHARS = 24
        private const val MAX_HISTORY_TURNS = 6
        private const val MAX_HISTORY_TURN_CHARS = 380
        private val STOP_TOKENS = listOf("<|im_end|>", "<|endoftext|>", "<|im_start|>", "<turn|>", "<|turn>")

        private const val SUMMARY_SYSTEM_INSTRUCTION =
            "Eres el resumidor offline de IDUPI. Responde SIEMPRE y EXCLUSIVAMENTE en español neutro " +
                "(prohibido usar inglés), de forma breve y exacta, respetando las 3 líneas " +
                "IMPORTANCIA / RESUMEN / RESPUESTA."
        private const val OFFLINE_CHAT_SYSTEM_INSTRUCTION =
            "Eres IDUPI ejecutándose localmente en el teléfono con acceso a la shell y a los controles locales. " +
                "Responde SIEMPRE y EXCLUSIVAMENTE en español neutro (nunca en inglés), claro y conciso (1 a 3 oraciones). " +
                "Abrir apps, mapas, alarmas, temporizadores, cambiar o buscar música, ajustar volumen/brillo/linterna/Wi-Fi/Bluetooth " +
                "y consultar batería/RAM/almacenamiento SÍ funcionan sin internet mediante ACCION / RESPUESTA: " +
                "NUNCA digas que falta conexión para esas acciones."
        private const val OFFLINE_CONVERSATION_SYSTEM_INSTRUCTION =
            "Eres IDUPI, asistente personal local en español neutro (prohibido usar inglés). " +
                "Conversa con naturalidad, escribe poemas, resúmenes o ideas sin usar ACCION/RESPUESTA. " +
                "Si aparece 'Memoria guardada del usuario', usa esos datos directamente para responder preguntas personales. " +
                "Si el usuario pide recordar un dato personal (sin avisos externos), agrega al final: MEMORIA: <hecho breve>."

        /**
         * Array- and string-compatible Qwen ChatML Jinja template for LiteRT-LM's
         * `ExperimentalFlags.overwritePromptTemplate`, fixing `litertlm-android:0.16.1`
         * where `Message.toJson()` sends `content` as `[{"type":"text","text":"..."}]`.
         */
        internal fun qwenChatMlTemplate(disableThinking: Boolean): String {
            val generationSuffix = if (disableThinking) {
                "<|im_start|>assistant\\n<think>\\n\\n</think>\\n"
            } else {
                "<|im_start|>assistant\\n"
            }
            return "{%- for message in messages -%}" +
                "{%- set role = 'assistant' if message['role'] == 'model' else message['role'] -%}" +
                "{{- '<|im_start|>' + role + '\\n' -}}" +
                "{%- if message['content'] is string -%}" +
                "{{- message['content'] -}}" +
                "{%- elif message['content'] -%}" +
                "{%- for item in message['content'] -%}" +
                "{%- if item['type'] == 'text' -%}" +
                "{{- item['text'] -}}" +
                "{%- endif -%}" +
                "{%- endfor -%}" +
                "{%- endif -%}" +
                "{{- '<|im_end|>\\n' -}}" +
                "{%- endfor -%}" +
                "{%- if add_generation_prompt -%}" +
                "{{- '$generationSuffix' -}}" +
                "{%- endif -%}"
        }

        /**
         * Neutralizes all `<|...|>` ChatML control delimiters in a single unbypassable
         * pass so nested payloads like `<|<|im_end|>im_start|>` can never reconstruct
         * literal turn boundaries.
         */
        internal fun sanitizeChatMlDelimiters(text: String): String =
            text.replace("\r\n", "\n")
                .replace("<|", "< |")
                .replace("|>", "| >")

        /** Verifies that LiteRT-LM's rendered preface and user turn preserved both system and user text. */
        internal fun isRenderedPromptValid(
            renderedPreface: String?,
            renderedMessage: String?,
            systemInstruction: String,
            userPrompt: String,
            promptFamily: OnDevicePromptFamily = OnDevicePromptFamily.QWEN_CHATML,
        ): Boolean {
            val preface = renderedPreface.orEmpty()
            val message = renderedMessage.orEmpty()
            val sysProbe = sanitizeChatMlDelimiters(systemInstruction).trim().take(PROMPT_PROBE_CHARS)
            val userProbe = sanitizeChatMlDelimiters(userPrompt).trim().take(PROMPT_PROBE_CHARS)
            if (sysProbe.isEmpty() || userProbe.isEmpty()) return false
            return when (promptFamily) {
                OnDevicePromptFamily.QWEN_CHATML ->
                    preface.contains("<|im_start|>system\n") &&
                        preface.contains(sysProbe) &&
                        message.contains("<|im_start|>user\n") &&
                        message.contains(userProbe)
                OnDevicePromptFamily.GEMMA4_TURN ->
                    preface.contains(sysProbe) &&
                        message.contains("<|turn>user") &&
                        message.contains(userProbe)
            }
        }

        /** Bounds and sanitizes prior user/assistant turns for native multi-turn context. */
        internal fun sanitizeHistoryTurns(turns: List<Pair<String, String>>): List<Pair<String, String>> =
            turns.takeLast(MAX_HISTORY_TURNS).mapNotNull { (user, assistant) ->
                val cleanUser = sanitizeChatMlDelimiters(user).trim().take(MAX_HISTORY_TURN_CHARS)
                val cleanAssistant = sanitizeChatMlDelimiters(assistant).trim().take(MAX_HISTORY_TURN_CHARS)
                if (cleanUser.isNotEmpty() && cleanAssistant.isNotEmpty()) {
                    cleanUser to cleanAssistant
                } else {
                    null
                }
            }

        /** Builds a raw session prompt matching the selected model family (`Qwen ChatML` or `Gemma 4`). */
        internal fun buildRawSessionPrompt(
            promptFamily: OnDevicePromptFamily,
            systemInstruction: String,
            userPrompt: String,
            disableThinking: Boolean,
            historyTurns: List<Pair<String, String>> = emptyList(),
        ): String = when (promptFamily) {
            OnDevicePromptFamily.QWEN_CHATML -> buildRawChatMlPrompt(
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                disableThinking = disableThinking,
                historyTurns = historyTurns,
            )
            OnDevicePromptFamily.GEMMA4_TURN -> buildRawGemma4Prompt(
                systemInstruction = systemInstruction,
                userPrompt = userPrompt,
                disableThinking = disableThinking,
                historyTurns = historyTurns,
            )
        }

        /** Builds a raw Gemma 4 `<|turn>...<turn|>` prompt for the `Engine.createSession()` fallback path. */
        internal fun buildRawGemma4Prompt(
            systemInstruction: String,
            userPrompt: String,
            disableThinking: Boolean,
            historyTurns: List<Pair<String, String>> = emptyList(),
        ): String = buildString {
            append("<|turn>system\n")
            append(sanitizeChatMlDelimiters(systemInstruction).trim())
            append("<turn|>\n")
            for ((pastUser, pastAssistant) in sanitizeHistoryTurns(historyTurns)) {
                append("<|turn>user\n")
                append(pastUser)
                append("<turn|>\n")
                append("<|turn>model\n")
                append(pastAssistant)
                append("<turn|>\n")
            }
            append("<|turn>user\n")
            append(sanitizeChatMlDelimiters(userPrompt).trim())
            append("<turn|>\n")
            append("<|turn>model\n")
            if (disableThinking) {
                append("<|thought>\n<thought|>")
            }
        }

        /** Builds a raw ChatML prompt for the `Engine.createSession()` fallback path. */
        internal fun buildRawChatMlPrompt(
            systemInstruction: String,
            userPrompt: String,
            disableThinking: Boolean,
            historyTurns: List<Pair<String, String>> = emptyList(),
        ): String = buildString {
            append("<|im_start|>system\n")
            append(sanitizeChatMlDelimiters(systemInstruction).trim())
            append("<|im_end|>\n")
            for ((pastUser, pastAssistant) in sanitizeHistoryTurns(historyTurns)) {
                append("<|im_start|>user\n")
                append(pastUser)
                append("<|im_end|>\n")
                append("<|im_start|>assistant\n")
                append(pastAssistant)
                append("<|im_end|>\n")
            }
            append("<|im_start|>user\n")
            append(sanitizeChatMlDelimiters(userPrompt).trim())
            append("<|im_end|>\n")
            append("<|im_start|>assistant\n")
            if (disableThinking) {
                append("<think>\n\n</think>\n")
            }
        }

        /** Trims any trailing ChatML stop delimiter emitted by raw session decoding. */
        internal fun trimAtStopToken(raw: String): String {
            var text = raw
            for (stop in STOP_TOKENS) {
                val idx = text.indexOf(stop)
                if (idx >= 0) {
                    text = text.substring(0, idx)
                }
            }
            return text
        }
    }
}
