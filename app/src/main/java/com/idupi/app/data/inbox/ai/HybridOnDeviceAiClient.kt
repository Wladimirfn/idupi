package com.idupi.app.data.inbox.ai

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.domain.model.InboxItem
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 2-tier hybrid on-device AI coordinator (Phase 2):
 * - Tier 1: Google AICore / Gemini Nano (`MlKitOnDeviceAiClient`) when the
 *   handset is whitelisted and AICore reports AVAILABLE (zero download).
 * - Tier 2: Google LiteRT-LM (`LiteRtOnDeviceAiClient`, GPU with CPU fallback)
 *   gated strictly by real handset capability (64-bit ARM, Android 11+, >=6 GB
 *   RAM — e.g. Galaxy S24 Ultra with Snapdragon 8 Gen 3), with user-selectable
 *   verified `.litertlm` models (`Qwen2.5-1.5B` Quality or `Qwen3-0.6B` Fast).
 */
class HybridOnDeviceAiClient(
    context: Context,
) : OnDeviceAiGateway {

    private val appContext = context.applicationContext
    private val aiCoreClient = MlKitOnDeviceAiClient()
    private val downloader = LiteRtModelDownloader(appContext)
    private val liteRtClient = LiteRtOnDeviceAiClient(cacheDirProvider = downloader::cacheDirFor)

    private val _state = MutableStateFlow(OnDeviceAiState())
    override val state: StateFlow<OnDeviceAiState> = _state.asStateFlow()

    /** Serializes downloads, model switches, and deletions so they never race on disk. */
    private val modelOpsMutex = Mutex()
    private val downloadJobLock = Any()
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var activeDownloadJob: Job? = null

    @Volatile
    private var isDownloading: Boolean = false

    @Volatile
    private var cachedHardware: DeviceAiHardware? = null

    @Volatile
    private var aiCoreChecked = false

    @Volatile
    private var aiCoreAvailability: OnDeviceAiAvailability = OnDeviceAiAvailability.UNAVAILABLE

    @Volatile
    private var orphanCleanupDone = false

    private fun hardware(): DeviceAiHardware =
        cachedHardware ?: OnDeviceHardwarePolicy.readDeviceHardware(appContext).also {
            cachedHardware = it
        }

    private suspend fun selectedPresetFromSettings(): OnDeviceAiModelPreset {
        val id = runCatching { SettingsProvider.repository.inboxSettings.first().onDeviceAiModelId }
            .getOrNull()
        return OnDeviceAiModelPreset.fromId(id)
    }

    private fun isAiCoreSupportedStatus(status: OnDeviceAiAvailability): Boolean =
        status == OnDeviceAiAvailability.AVAILABLE ||
            status == OnDeviceAiAvailability.DOWNLOADABLE ||
            status == OnDeviceAiAvailability.DOWNLOADING

    override suspend fun refreshStatus(): OnDeviceAiAvailability = withContext(Dispatchers.IO) {
        if (isDownloading) {
            return@withContext OnDeviceAiAvailability.DOWNLOADING
        }
        if (!orphanCleanupDone && modelOpsMutex.tryLock()) {
            try {
                if (!orphanCleanupDone && !isDownloading) {
                    downloader.cleanupOrphanPartFiles()
                    orphanCleanupDone = true
                }
            } finally {
                modelOpsMutex.unlock()
            }
        }
        refreshStatusInternal()
    }

    private suspend fun refreshStatusInternal(): OnDeviceAiAvailability {
        val hw = hardware()
        val hwSummary = OnDeviceHardwarePolicy.formatHardwareSummary(hw)
        val preset = selectedPresetFromSettings()
        val downloaded = downloader.downloadedPresets()

        if (_state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
            _state.value = _state.value.copy(
                availability = OnDeviceAiAvailability.CHECKING,
                selectedModel = preset,
                downloadedModels = downloaded,
                hardwareSummary = hwSummary,
            )
        }

        // Tier 1: check Google AICore once (or whenever previously reported supported).
        if (!aiCoreChecked || isAiCoreSupportedStatus(aiCoreAvailability)) {
            val aiCoreStatus = runCatching { aiCoreClient.refreshStatus() }
                .getOrDefault(OnDeviceAiAvailability.UNAVAILABLE)
            aiCoreChecked = true
            aiCoreAvailability = aiCoreStatus
        }
        if (isDownloading) {
            return OnDeviceAiAvailability.DOWNLOADING
        }
        if (isAiCoreSupportedStatus(aiCoreAvailability)) {
            val aiCoreStatus = aiCoreAvailability
            _state.value = OnDeviceAiState(
                availability = aiCoreStatus,
                engineKind = OnDeviceAiEngineKind.AICORE,
                selectedModel = preset,
                downloadedModels = downloaded,
                hardwareSummary = hwSummary,
                testResult = _state.value.testResult.takeIf { aiCoreStatus == OnDeviceAiAvailability.AVAILABLE },
            )
            return aiCoreStatus
        }

        // Tier 2: real hardware capability gate for LiteRT-LM on GPU/CPU.
        if (!OnDeviceHardwarePolicy.isLiteRtCapable(hw)) {
            _state.value = OnDeviceAiState(
                availability = OnDeviceAiAvailability.UNAVAILABLE,
                engineKind = OnDeviceAiEngineKind.NONE,
                selectedModel = preset,
                downloadedModels = downloaded,
                hardwareSummary = hwSummary,
                detail = "Requiere Android 11+, CPU 64-bit y al menos 6 GB de RAM.",
            )
            return OnDeviceAiAvailability.UNAVAILABLE
        }

        val ready = preset in downloaded
        val availability = if (ready) {
            OnDeviceAiAvailability.AVAILABLE
        } else {
            OnDeviceAiAvailability.DOWNLOADABLE
        }
        _state.value = OnDeviceAiState(
            availability = availability,
            engineKind = liteRtClient.currentEngineKind(),
            selectedModel = preset,
            downloadedModels = downloaded,
            hardwareSummary = hwSummary,
            testResult = _state.value.testResult.takeIf { ready },
        )
        return availability
    }

    override suspend fun releaseNow() {
        liteRtClient.unload()
    }

    override suspend fun selectModel(preset: OnDeviceAiModelPreset) {
        if (!modelOpsMutex.tryLock()) return
        try {
            SettingsProvider.repository.setInboxOnDeviceAiModelId(preset.id)
            liteRtClient.unload()
            _state.update { it.copy(selectedModel = preset, testResult = null, detail = null) }
            refreshStatusInternal()
        } finally {
            modelOpsMutex.unlock()
        }
    }

    override suspend fun downloadModel(): Boolean {
        val job = synchronized(downloadJobLock) {
            activeDownloadJob?.takeIf { it.isActive }
                ?: downloadScope.launch { runDownloadLocked() }.also { activeDownloadJob = it }
        }
        job.join()
        return _state.value.availability == OnDeviceAiAvailability.AVAILABLE
    }

    override fun cancelDownload() {
        downloader.cancelActiveDownload()
        synchronized(downloadJobLock) {
            activeDownloadJob?.cancel()
        }
    }

    private suspend fun runDownloadLocked() {
        modelOpsMutex.withLock {
            isDownloading = true
            try {
                // Tier 1 (AICore): if device is Google-whitelisted and downloadable, download via AICore.
                if (aiCoreAvailability == OnDeviceAiAvailability.DOWNLOADABLE ||
                    aiCoreAvailability == OnDeviceAiAvailability.DOWNLOADING
                ) {
                    val mirrorJob = downloadScope.launch {
                        aiCoreClient.state.collect { core ->
                            if (core.availability == OnDeviceAiAvailability.DOWNLOADING) {
                                _state.update {
                                    it.copy(
                                        availability = OnDeviceAiAvailability.DOWNLOADING,
                                        engineKind = OnDeviceAiEngineKind.AICORE,
                                        downloadProgressPercent = core.downloadProgressPercent,
                                        downloadedMb = null,
                                        totalMb = null,
                                        detail = null,
                                    )
                                }
                            }
                        }
                    }
                    val ok = try {
                        aiCoreClient.downloadModel()
                    } finally {
                        mirrorJob.cancel()
                    }
                    val aiCoreDetail = aiCoreClient.state.value.detail
                    isDownloading = false
                    refreshStatusInternal()
                    if (!ok && !aiCoreDetail.isNullOrBlank()) {
                        _state.update { it.copy(detail = aiCoreDetail) }
                    }
                    return@withLock
                }

                val hw = hardware()
                if (!OnDeviceHardwarePolicy.isLiteRtCapable(hw)) {
                    isDownloading = false
                    refreshStatusInternal()
                    return@withLock
                }
                val preset = selectedPresetFromSettings()
                if (!OnDeviceHardwarePolicy.hasEnoughRamForPreset(hw, preset)) {
                    isDownloading = false
                    refreshStatusInternal()
                    _state.update {
                        it.copy(
                            detail = "${preset.title} requiere al menos ${preset.minRamGb} GB de RAM. Elige un modelo más liviano.",
                        )
                    }
                    return@withLock
                }
                val totalMb = (preset.expectedBytes / MB_BYTES).toInt().coerceAtLeast(1)
                _state.update {
                    it.copy(
                        availability = OnDeviceAiAvailability.DOWNLOADING,
                        engineKind = liteRtClient.currentEngineKind(),
                        selectedModel = preset,
                        downloadProgressPercent = 0,
                        downloadedMb = 0,
                        totalMb = totalMb,
                        detail = null,
                        testResult = null,
                    )
                }

                try {
                    when (
                        val outcome = downloader.download(preset) { downloadedBytes, expected ->
                            val denom = expected.coerceAtLeast(1L)
                            val pct = ((downloadedBytes * 100L) / denom).toInt().coerceIn(0, 99)
                            _state.update {
                                it.copy(
                                    availability = OnDeviceAiAvailability.DOWNLOADING,
                                    downloadProgressPercent = pct,
                                    downloadedMb = (downloadedBytes / MB_BYTES).toInt(),
                                    totalMb = (denom / MB_BYTES).toInt().coerceAtLeast(1),
                                )
                            }
                        }
                    ) {
                        is ModelDownloadOutcome.Success -> {
                            val downloaded = downloader.downloadedPresets()
                            _state.update {
                                it.copy(
                                    availability = OnDeviceAiAvailability.AVAILABLE,
                                    engineKind = liteRtClient.currentEngineKind(),
                                    downloadedModels = downloaded,
                                    downloadProgressPercent = null,
                                    downloadedMb = null,
                                    totalMb = null,
                                    detail = null,
                                )
                            }
                        }
                        is ModelDownloadOutcome.Failed -> {
                            val downloaded = downloader.downloadedPresets()
                            _state.update {
                                it.copy(
                                    availability = if (preset in downloaded) {
                                        OnDeviceAiAvailability.AVAILABLE
                                    } else {
                                        OnDeviceAiAvailability.DOWNLOADABLE
                                    },
                                    downloadedModels = downloaded,
                                    downloadProgressPercent = null,
                                    downloadedMb = null,
                                    totalMb = null,
                                    detail = outcome.message,
                                )
                            }
                        }
                        ModelDownloadOutcome.Cancelled -> {
                            val downloaded = downloader.downloadedPresets()
                            _state.update {
                                it.copy(
                                    availability = if (preset in downloaded) {
                                        OnDeviceAiAvailability.AVAILABLE
                                    } else {
                                        OnDeviceAiAvailability.DOWNLOADABLE
                                    },
                                    downloadedModels = downloaded,
                                    downloadProgressPercent = null,
                                    downloadedMb = null,
                                    totalMb = null,
                                    detail = "Descarga cancelada.",
                                )
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    val downloaded = downloader.downloadedPresets()
                    _state.update {
                        it.copy(
                            availability = if (preset in downloaded) {
                                OnDeviceAiAvailability.AVAILABLE
                            } else {
                                OnDeviceAiAvailability.DOWNLOADABLE
                            },
                            downloadedModels = downloaded,
                            downloadProgressPercent = null,
                            downloadedMb = null,
                            totalMb = null,
                            detail = "Descarga cancelada.",
                        )
                    }
                    throw cancelled
                }
            } finally {
                isDownloading = false
                synchronized(downloadJobLock) {
                    activeDownloadJob = null
                }
            }
        }
    }

    override suspend fun deleteModel(preset: OnDeviceAiModelPreset) = withContext(Dispatchers.IO) {
        if (!modelOpsMutex.tryLock()) return@withContext
        try {
            liteRtClient.unload()
            downloader.deleteModel(preset)
            _state.update { it.copy(testResult = null, detail = null) }
            refreshStatusInternal()
            Unit
        } finally {
            modelOpsMutex.unlock()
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

        if (aiCoreAvailability == OnDeviceAiAvailability.AVAILABLE) {
            val aiCoreResult = aiCoreClient.analyzeConversation(
                conversation = conversation,
                appLabel = appLabel,
                isGroup = isGroup,
                isChat = isChat,
                messages = messages,
            )
            if (aiCoreResult != null) return@withContext aiCoreResult
        }

        val preset = selectedPresetFromSettings()
        if (!downloader.isDownloaded(preset)) return@withContext null
        val result = liteRtClient.analyzeConversation(
            preset = preset,
            modelFile = downloader.modelFile(preset),
            conversation = conversation,
            appLabel = appLabel,
            isGroup = isGroup,
            isChat = isChat,
            messages = messages,
        )
        // Update engine badge in case GPU fell back to CPU on initialization.
        _state.update { it.copy(engineKind = liteRtClient.currentEngineKind()) }
        result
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

        if (aiCoreAvailability == OnDeviceAiAvailability.AVAILABLE) {
            val aiCoreReply = aiCoreClient.answerOfflinePrompt(
                prompt = prompt,
                recentAlertsContext = recentAlertsContext,
                conversationHistory = conversationHistory,
                compactedSummary = compactedSummary,
                memoryContext = memoryContext,
                allowDeviceActions = allowDeviceActions,
                extraSystemInstruction = extraSystemInstruction,
            )
            if (!aiCoreReply.isNullOrBlank()) return@withContext aiCoreReply
        }

        val preset = selectedPresetFromSettings()
        if (!downloader.isDownloaded(preset)) return@withContext null
        val reply = liteRtClient.answerOfflinePrompt(
            preset = preset,
            modelFile = downloader.modelFile(preset),
            userPrompt = prompt,
            recentAlertsContext = recentAlertsContext,
            conversationHistory = conversationHistory,
            compactedSummary = compactedSummary,
            memoryContext = memoryContext,
            allowDeviceActions = allowDeviceActions,
            extraSystemInstruction = extraSystemInstruction,
        )
        _state.update { it.copy(engineKind = liteRtClient.currentEngineKind()) }
        reply
    }

    override suspend fun runSelfTest(): String? = withContext(Dispatchers.IO) {
        if (_state.value.isTesting) return@withContext null
        _state.update { it.copy(isTesting = true, detail = null, testResult = null) }
        val started = SystemClock.elapsedRealtime()
        try {
            val sample = listOf(
                InboxItem(
                    id = "local:selftest-1",
                    app = "whatsapp",
                    appLabel = "WhatsApp",
                    sender = "Ana",
                    conversation = "Ana",
                    text = "Oye, ¿al final pasamos a buscar las llaves a las 7?",
                ),
                InboxItem(
                    id = "local:selftest-2",
                    app = "whatsapp",
                    appLabel = "WhatsApp",
                    sender = "Ana",
                    conversation = "Ana",
                    text = "Avísame antes de salir así bajo al portón.",
                ),
            )
            val result = analyzeConversation(
                conversation = "Ana",
                appLabel = "WhatsApp",
                isGroup = false,
                isChat = true,
                messages = sample,
            )
            val elapsedSec = (SystemClock.elapsedRealtime() - started) / 1000.0
            if (result == null) {
                val msg = "No se pudo completar la prueba local (tiempo agotado o modelo no disponible). Reintenta."
                _state.update { it.copy(isTesting = false, detail = msg) }
                return@withContext null
            }
            val backendLabel = when (_state.value.engineKind) {
                OnDeviceAiEngineKind.AICORE -> "AICore"
                OnDeviceAiEngineKind.LITERT_GPU -> "LiteRT GPU"
                OnDeviceAiEngineKind.LITERT_CPU -> "LiteRT CPU"
                OnDeviceAiEngineKind.NONE -> "Local"
            }
            val formatted = buildString {
                append(String.format(Locale.ROOT, "OK (%s · %.1fs): %s", backendLabel, elapsedSec, result.summary))
                if (result.suggestedReply.isNotBlank()) {
                    append("\nSugerencia: «${result.suggestedReply}»")
                }
            }
            _state.update { it.copy(isTesting = false, testResult = formatted, detail = null) }
            formatted
        } catch (cancelled: CancellationException) {
            _state.update { it.copy(isTesting = false) }
            throw cancelled
        } catch (error: Throwable) {
            Log.w(TAG, "self-test failed: ${error.javaClass.simpleName}")
            _state.update { it.copy(isTesting = false, detail = "Error al probar el modelo offline.") }
            null
        }
    }

    companion object {
        private const val TAG = "IdupiHybridAi"
        private const val MB_BYTES = 1024L * 1024L
    }
}
