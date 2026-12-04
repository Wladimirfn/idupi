package com.idupi.app.data.inbox.ai

import com.idupi.app.domain.model.InboxItem
import kotlinx.coroutines.flow.StateFlow

/** Runtime capability of on-device offline AI (AICore or LiteRT-LM). */
enum class OnDeviceAiAvailability {
    /** Probe has not run yet. */
    UNKNOWN,

    /** Currently checking device hardware and AICore status. */
    CHECKING,

    /** Ready for offline inference right now. */
    AVAILABLE,

    /** Device has capable hardware (AICore or 64-bit >=6 GB RAM); model can be downloaded. */
    DOWNLOADABLE,

    /** Model assets are actively downloading. */
    DOWNLOADING,

    /** Device lacks compatible hardware; offline AI stays cleanly disabled. */
    UNAVAILABLE,
}

/** Which local engine is powering offline summarization on this handset. */
enum class OnDeviceAiEngineKind {
    NONE,
    AICORE,
    LITERT_GPU,
    LITERT_CPU,
}

/** Prompt/template dialect used by a LiteRT-LM model bundle. */
enum class OnDevicePromptFamily {
    /** Qwen2.5 / Qwen3 ChatML (`<|im_start|>...<|im_end|>`), needs array-safe Jinja override on 0.16.1. */
    QWEN_CHATML,

    /** Gemma 4 (`<|turn>role\n...<turn|>`), ships a native sequence-aware Jinja template. */
    GEMMA4_TURN,
}

/**
 * Curated open-weight `.litertlm` bundles hosted on Google's official
 * `litert-community` Hugging Face hub (public HTTPS, zero auth, SHA-256 verified).
 */
enum class OnDeviceAiModelPreset(
    val id: String,
    val title: String,
    val shortLabel: String,
    val sizeLabel: String,
    val fileName: String,
    val downloadUrl: String,
    val expectedBytes: Long,
    val sha256: String,
    val disableThinking: Boolean,
    val promptFamily: OnDevicePromptFamily = OnDevicePromptFamily.QWEN_CHATML,
    val minRamGb: Int = 6,
) {
    PRO_QWEN3_4B(
        id = "qwen3_4b",
        title = "Pro · Qwen 3 (4B)",
        shortLabel = "Pro · Qwen 3 4B",
        sizeLabel = "~2,5 GB",
        fileName = "qwen3_4b_instruct_2507_mixed_int4.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3-4B-Instruct-2507/resolve/main/qwen3_4b_instruct_2507_mixed_int4.litertlm",
        expectedBytes = 2_659_057_664L,
        sha256 = "9e48b165836256f5344d9d044930607b9c47f6ef34e27f82e96881664f3ba2fd",
        disableThinking = false,
        promptFamily = OnDevicePromptFamily.QWEN_CHATML,
        minRamGb = 8,
    ),
    PRO_GEMMA4_E4B(
        id = "gemma4_e4b",
        title = "Pro · Gemma 4 (E4B)",
        shortLabel = "Pro · Gemma 4 E4B",
        sizeLabel = "~3,4 GB",
        fileName = "gemma-4-E4B-it.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/gemma-4-E4B-it-litert-lm/resolve/main/gemma-4-E4B-it.litertlm",
        expectedBytes = 3_659_530_240L,
        sha256 = "0b2a8980ce155fd97673d8e820b4d29d9c7d99b8fa6806f425d969b145bd52e0",
        disableThinking = true,
        promptFamily = OnDevicePromptFamily.GEMMA4_TURN,
        minRamGb = 10,
    ),
    QUALITY_QWEN25_15B(
        id = "qwen25_15b",
        title = "Calidad · Qwen 2.5 (1,5B)",
        shortLabel = "Calidad · 1,5B",
        sizeLabel = "~1,5 GB",
        fileName = "Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen2.5-1.5B-Instruct/resolve/main/Qwen2.5-1.5B-Instruct_multi-prefill-seq_q8_ekv4096.litertlm",
        expectedBytes = 1_597_922_856L,
        sha256 = "c4a9b7289365ab80fe599b844b77ad253eb3c53fb0e5d963d699146a6f01255e",
        disableThinking = false,
        promptFamily = OnDevicePromptFamily.QWEN_CHATML,
        minRamGb = 6,
    ),
    FAST_QWEN3_06B(
        id = "qwen3_06b",
        title = "Rápido · Qwen 3 (0,6B)",
        shortLabel = "Rápido · 0,6B",
        sizeLabel = "~585 MB",
        fileName = "Qwen3-0.6B.litertlm",
        downloadUrl = "https://huggingface.co/litert-community/Qwen3-0.6B/resolve/main/Qwen3-0.6B.litertlm",
        expectedBytes = 613_722_264L,
        sha256 = "c5f39b4191926786c3e6668b62af4d6eb15248dfc7a5348252a9b406f33f2108",
        disableThinking = true,
        promptFamily = OnDevicePromptFamily.QWEN_CHATML,
        minRamGb = 6,
    ),
    ;

    companion object {
        val DEFAULT: OnDeviceAiModelPreset = QUALITY_QWEN25_15B

        fun fromId(raw: String?): OnDeviceAiModelPreset =
            entries.firstOrNull { it.id == raw } ?: DEFAULT
    }
}

/** Observable status surfaced in Ajustes > Alertas. */
data class OnDeviceAiState(
    val availability: OnDeviceAiAvailability = OnDeviceAiAvailability.UNKNOWN,
    val engineKind: OnDeviceAiEngineKind = OnDeviceAiEngineKind.NONE,
    val selectedModel: OnDeviceAiModelPreset = OnDeviceAiModelPreset.DEFAULT,
    val downloadedModels: Set<OnDeviceAiModelPreset> = emptySet(),
    val downloadProgressPercent: Int? = null,
    val downloadedMb: Int? = null,
    val totalMb: Int? = null,
    val hardwareSummary: String? = null,
    val detail: String? = null,
    val isTesting: Boolean = false,
    val testResult: String? = null,
) {
    val isHardwareSupported: Boolean
        get() = availability == OnDeviceAiAvailability.AVAILABLE ||
            availability == OnDeviceAiAvailability.DOWNLOADABLE ||
            availability == OnDeviceAiAvailability.DOWNLOADING
}

/** Structured offline summary produced locally on-device. */
data class OnDeviceAnalysisResult(
    val summary: String,
    val importance: String?,
    val suggestedReply: String,
)

/**
 * Seam for on-device offline alert analysis. Production runs a 2-tier hybrid
 * (AICore Gemini Nano when whitelisted, else Google LiteRT-LM on GPU/CPU for
 * capable handsets); JVM tests inject a deterministic fake.
 */
interface OnDeviceAiGateway {
    val state: StateFlow<OnDeviceAiState>

    suspend fun refreshStatus(): OnDeviceAiAvailability

    suspend fun downloadModel(): Boolean

    fun cancelDownload() = Unit

    suspend fun selectModel(preset: OnDeviceAiModelPreset) = Unit

    suspend fun deleteModel(preset: OnDeviceAiModelPreset) = Unit

    suspend fun runSelfTest(): String? = null

    /**
     * Frees the resident on-device model right away instead of waiting for
     * the idle unload. The car cockpit calls it after every local answer, so
     * the model never stays loaded (and heating the phone) between prompts.
     */
    suspend fun releaseNow() = Unit

    suspend fun analyzeConversation(
        conversation: String,
        appLabel: String,
        isGroup: Boolean,
        isChat: Boolean,
        messages: List<InboxItem>,
    ): OnDeviceAnalysisResult?

    /**
     * Answers a free-form dictated/typed bubble prompt locally on-device when
     * the PC server is unreachable (offline mode). Returns null if on-device AI
     * is unavailable or inference fails.
     */
    suspend fun answerOfflinePrompt(
        prompt: String,
        recentAlertsContext: String? = null,
        conversationHistory: List<Pair<String, String>> = emptyList(),
        compactedSummary: String? = null,
        memoryContext: String? = null,
        allowDeviceActions: Boolean = true,
        extraSystemInstruction: String? = null,
    ): String? = null
}
