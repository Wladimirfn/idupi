package com.idupi.app.data.inbox.ai

import android.util.Log
import com.google.mlkit.genai.common.DownloadStatus
import com.google.mlkit.genai.common.FeatureStatus
import com.google.mlkit.genai.prompt.Generation
import com.google.mlkit.genai.prompt.GenerativeModel
import com.google.mlkit.genai.prompt.TextPart
import com.google.mlkit.genai.prompt.generateContentRequest
import com.idupi.app.IduPiApp
import com.idupi.app.domain.model.InboxItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android ML Kit GenAI Prompt API adapter over Google AICore (Gemini Nano).
 *
 * Runs strictly on-device on NPU-capable handsets. On phones without AICore or
 * compatible hardware, [refreshStatus] resolves cleanly to
 * [OnDeviceAiAvailability.UNAVAILABLE] and no inference or model download is
 * attempted. All inference is serialized through [inferenceMutex] because AICore
 * serves one generation session at a time.
 */
class MlKitOnDeviceAiClient : OnDeviceAiGateway {

    private val _state = MutableStateFlow(OnDeviceAiState())
    override val state: StateFlow<OnDeviceAiState> = _state.asStateFlow()

    private val modelLock = Any()
    private val inferenceMutex = Mutex()
    private val downloadMutex = Mutex()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var model: GenerativeModel? = null

    private fun getOrCreateModel(): GenerativeModel? {
        model?.let { return it }
        synchronized(modelLock) {
            model?.let { return it }
            return try {
                Generation.getClient().also { model = it }
            } catch (error: Throwable) {
                Log.i(TAG, "on-device AI unavailable on this device: ${error.javaClass.simpleName}")
                _state.value = OnDeviceAiState(
                    availability = OnDeviceAiAvailability.UNAVAILABLE,
                    detail = "Este teléfono no cuenta con AICore / NPU compatible.",
                )
                null
            }
        }
    }

    override suspend fun refreshStatus(): OnDeviceAiAvailability = withContext(Dispatchers.IO) {
        if (downloadMutex.isLocked) {
            return@withContext OnDeviceAiAvailability.DOWNLOADING
        }
        val client = getOrCreateModel() ?: return@withContext OnDeviceAiAvailability.UNAVAILABLE
        if (_state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
            _state.value = OnDeviceAiState(availability = OnDeviceAiAvailability.CHECKING)
        }
        queryStatus(client)
    }

    private suspend fun queryStatus(client: GenerativeModel): OnDeviceAiAvailability = try {
        val mapped = when (client.checkStatus()) {
            FeatureStatus.AVAILABLE -> OnDeviceAiAvailability.AVAILABLE
            FeatureStatus.DOWNLOADABLE -> OnDeviceAiAvailability.DOWNLOADABLE
            FeatureStatus.DOWNLOADING -> OnDeviceAiAvailability.DOWNLOADING
            else -> OnDeviceAiAvailability.UNAVAILABLE
        }
        _state.value = OnDeviceAiState(availability = mapped)
        mapped
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Throwable) {
        Log.w(TAG, "failed to check on-device AI status: ${error.javaClass.simpleName}")
        _state.value = OnDeviceAiState(
            availability = OnDeviceAiAvailability.UNAVAILABLE,
            detail = "No disponible en este equipo.",
        )
        OnDeviceAiAvailability.UNAVAILABLE
    }

    override suspend fun downloadModel(): Boolean {
        // Run inside a process-scoped coroutine so leaving Settings or rotating
        // the screen never orphans an active AICore model download.
        val job = downloadScope.launch {
            runDownloadLocked()
        }
        job.join()
        return _state.value.availability == OnDeviceAiAvailability.AVAILABLE
    }

    private suspend fun runDownloadLocked() {
        downloadMutex.withLock {
            val client = getOrCreateModel() ?: return@withLock
            val current = queryStatus(client)
            if (current == OnDeviceAiAvailability.AVAILABLE ||
                current == OnDeviceAiAvailability.UNAVAILABLE
            ) {
                return@withLock
            }

            var expectedBytes = 0L
            var terminalReported = false
            _state.value = OnDeviceAiState(
                availability = OnDeviceAiAvailability.DOWNLOADING,
                downloadProgressPercent = 0,
            )
            try {
                withTimeout(DOWNLOAD_TIMEOUT_MS) {
                    client.download().collect { status ->
                        when (status) {
                            is DownloadStatus.DownloadStarted -> {
                                expectedBytes = status.bytesToDownload
                                _state.value = OnDeviceAiState(
                                    availability = OnDeviceAiAvailability.DOWNLOADING,
                                    downloadProgressPercent = 0,
                                )
                            }
                            is DownloadStatus.DownloadProgress -> {
                                val pct = if (expectedBytes > 0L) {
                                    ((status.totalBytesDownloaded * 100L) / expectedBytes)
                                        .toInt()
                                        .coerceIn(0, 99)
                                } else {
                                    null
                                }
                                _state.value = OnDeviceAiState(
                                    availability = OnDeviceAiAvailability.DOWNLOADING,
                                    downloadProgressPercent = pct,
                                )
                            }
                            DownloadStatus.DownloadCompleted -> {
                                terminalReported = true
                                _state.value = OnDeviceAiState(
                                    availability = OnDeviceAiAvailability.AVAILABLE,
                                )
                            }
                            is DownloadStatus.DownloadFailed -> {
                                terminalReported = true
                                Log.w(TAG, "on-device model download failed: ${status.e.javaClass.simpleName}")
                                _state.value = OnDeviceAiState(
                                    availability = OnDeviceAiAvailability.DOWNLOADABLE,
                                    detail = "No se pudo descargar el modelo offline. Reintenta con Wi-Fi.",
                                )
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                terminalReported = true
                Log.w(TAG, "on-device model download error: ${error.javaClass.simpleName}")
                _state.value = OnDeviceAiState(
                    availability = OnDeviceAiAvailability.DOWNLOADABLE,
                    detail = "Error al descargar el modelo offline.",
                )
            } finally {
                if (!terminalReported || _state.value.availability == OnDeviceAiAvailability.DOWNLOADING) {
                    withContext(NonCancellable) {
                        val refreshed = queryStatus(client)
                        if (refreshed == OnDeviceAiAvailability.DOWNLOADING) {
                            _state.value = OnDeviceAiState(
                                availability = OnDeviceAiAvailability.DOWNLOADABLE,
                                detail = "La descarga no finalizó. Reintenta con Wi-Fi.",
                            )
                        }
                    }
                }
            }
        }
    }

    override suspend fun analyzeConversation(
        conversation: String,
        appLabel: String,
        isGroup: Boolean,
        isChat: Boolean,
        messages: List<InboxItem>,
    ): OnDeviceAnalysisResult? = withContext(Dispatchers.IO) {
        if (messages.isEmpty()) return@withContext null
        val availability = if (_state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
            refreshStatus()
        } else {
            _state.value.availability
        }
        if (availability != OnDeviceAiAvailability.AVAILABLE) return@withContext null
        val client = getOrCreateModel() ?: return@withContext null

        val prompt = OnDeviceSummaryPolicy.buildSpanishPrompt(
            conversation = conversation,
            appLabel = appLabel,
            isGroup = isGroup,
            isChat = isChat,
            messages = messages,
        )

        withTimeoutOrNull(OnDeviceSummaryPolicy.INFERENCE_TIMEOUT_MS) {
            inferenceMutex.withLock {
                try {
                    val response = client.generateContent(
                        generateContentRequest(TextPart(prompt)) {
                            temperature = 0.2f
                            topK = 20
                            maxOutputTokens = 160
                            candidateCount = 1
                        },
                    )
                    val raw = response.candidates.firstOrNull()?.text.orEmpty()
                    OnDeviceSummaryPolicy.parseResponse(raw, isChat = isChat)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Log.w(TAG, "on-device inference failed: ${error.javaClass.simpleName}")
                    null
                }
            }
        } ?: run {
            Log.w(TAG, "on-device inference timed out")
            null
        }
    }

    override suspend fun answerOfflinePrompt(
        prompt: String,
        recentAlertsContext: String?,
        conversationHistory: List<Pair<String, String>>,
        compactedSummary: String?,
        memoryContext: String?,
        allowDeviceActions: Boolean,
        extraSystemInstruction: String?,
    ): String? = withContext(Dispatchers.IO) {
        if (prompt.isBlank()) return@withContext null
        val availability = if (_state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
            refreshStatus()
        } else {
            _state.value.availability
        }
        if (availability != OnDeviceAiAvailability.AVAILABLE) return@withContext null
        val client = getOrCreateModel() ?: return@withContext null

        val useActionMode = allowDeviceActions && recentAlertsContext.isNullOrBlank()
        val fullPrompt = buildString {
            appendLine(
                if (useActionMode) {
                    "Eres IDUPI en modo offline en el teléfono. Responde SIEMPRE en español neutro, claro y directo."
                } else {
                    "Eres IDUPI conversando en el teléfono sin conexión. Responde SIEMPRE en español neutro, de forma natural, creativa y útil."
                },
            )
            if (conversationHistory.isNotEmpty()) {
                appendLine("Turnos recientes de esta conversación:")
                conversationHistory.takeLast(4).forEach { (u, a) ->
                    appendLine("- Usuario: ${u.take(220)}")
                    appendLine("  Asistente: ${a.take(260)}")
                }
            }
            val extraLine = extraSystemInstruction?.trim().orEmpty()
            if (extraLine.isNotEmpty()) {
                appendLine(extraLine)
            }
            appendLine()
            append(
                if (useActionMode) {
                    OnDeviceSummaryPolicy.buildOfflineChatPrompt(
                        userPrompt = prompt,
                        recentAlertsContext = recentAlertsContext,
                        nowLabel = OnDeviceSummaryPolicy.formatCurrentDateTimeLabel(),
                        compactedSummary = compactedSummary,
                        memoryContext = memoryContext,
                    )
                } else {
                    OnDeviceSummaryPolicy.buildConversationalOfflinePrompt(
                        userPrompt = prompt,
                        recentAlertsContext = recentAlertsContext,
                        nowLabel = OnDeviceSummaryPolicy.formatCurrentDateTimeLabel(),
                        compactedSummary = compactedSummary,
                        memoryContext = memoryContext,
                    )
                },
            )
        }

        withTimeoutOrNull(OnDeviceSummaryPolicy.INFERENCE_TIMEOUT_MS) {
            inferenceMutex.withLock {
                try {
                    val response = client.generateContent(
                        generateContentRequest(TextPart(fullPrompt)) {
                            temperature = if (useActionMode) 0.2f else 0.55f
                            topK = if (useActionMode) 20 else 40
                            maxOutputTokens = if (useActionMode) {
                                OnDeviceSummaryPolicy.CHAT_MAX_OUTPUT_TOKENS
                            } else {
                                OnDeviceSummaryPolicy.CONVERSATION_MAX_OUTPUT_TOKENS
                            }
                            candidateCount = 1
                        },
                    )
                    val raw = response.candidates.firstOrNull()?.text.orEmpty()
                    OnDeviceSummaryPolicy.sanitizeOfflineReply(raw)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Throwable) {
                    Log.w(TAG, "on-device offline prompt failed: ${error.javaClass.simpleName}")
                    null
                }
            }
        }
    }

    fun close() {
        synchronized(modelLock) {
            runCatching { model?.close() }
            model = null
        }
    }

    companion object {
        private const val TAG = "IdupiOnDeviceAi"
        private const val DOWNLOAD_TIMEOUT_MS = 10 * 60_000L
    }
}

/** Process-wide gateway shared by the listener, Alertas, and Ajustes. */
object OnDeviceAiProvider {
    private val hybrid by lazy { HybridOnDeviceAiClient(IduPiApp.instance) }
    val gateway: OnDeviceAiGateway get() = hybrid

    /** Returns null on plain JVM unit tests where [IduPiApp] has not started. */
    fun getOrNull(): OnDeviceAiGateway? = try {
        IduPiApp.instance
        hybrid
    } catch (_: UninitializedPropertyAccessException) {
        null
    }
}
