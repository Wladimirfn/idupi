package com.idupi.app.data.car

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.inbox.ai.OfflinePhoneActionPolicy
import com.idupi.app.data.inbox.ai.OnDeviceAiAvailability
import com.idupi.app.data.inbox.ai.OnDeviceAiGateway
import com.idupi.app.data.inbox.ai.OnDeviceAiProvider
import com.idupi.app.data.inbox.ai.OnDeviceSummaryPolicy
import com.idupi.app.data.phone.control.IdupiAccessibilityService
import com.idupi.app.data.phone.control.PhoneCommand
import com.idupi.app.data.phone.control.SystemAction
import com.idupi.app.data.phone.memory.MemoryCommand
import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.data.phone.memory.PhoneMemoryPolicy
import com.idupi.app.data.phone.memory.PhoneMemoryProvider
import com.idupi.app.data.phone.offline.OfflineAssistantIntent
import com.idupi.app.data.phone.offline.OfflineAssistantPolicy
import com.idupi.app.data.phone.offline.OfflineVoiceRecorder
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.nav.IduCarNavRouteHandoff
import com.idupi.app.data.vehicle.VehicleResearchOutcome
import com.idupi.app.data.vehicle.VehicleResearchPolicy
import com.idupi.app.data.vehicle.VehicleResearchTurn
import com.idupi.app.domain.model.InboxSettings
import com.idupi.app.domain.model.PhoneAgentTurn
import com.idupi.app.domain.model.PhoneAgentTurnStartResult
import com.idupi.app.domain.model.PhoneAgentTurnStatus
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Typed result of attempting to reply to an open messaging alert from Android Auto. */
data class CarReplyOutcome(
    val sent: Boolean,
    val message: String,
)

/**
 * R7e/R10h: typed outcome of one PC agent turn.
 *
 * [Unreachable] and [Failed] are the only outcomes that may load the on-device
 * model. [TimedOut] means the PC was reachable but stopped being worth waiting
 * for: the phone answers with the matching line instead of paying the local
 * model's load and heat. [reason] distinguishes a silent agent (stall), the
 * absolute server cap, and a caller's explicit short budget.
 */
internal sealed interface CarPcTurnOutcome {
    data class Answer(val text: String) : CarPcTurnOutcome
    object Unreachable : CarPcTurnOutcome
    object Failed : CarPcTurnOutcome
    data class TimedOut(
        val reason: CarPcTimeoutReason = CarPcTimeoutReason.STALLED,
    ) : CarPcTurnOutcome
}

/** R10h: why a PC turn stopped waiting; the token reaches the content-free log. */
internal enum class CarPcTimeoutReason(val token: String) {
    /** 60 s without any sign of life: the agent child went silent. */
    STALLED("stalled"),

    /** The absolute cap, equal to the server's own turn timeout, was reached. */
    CAPPED("capped"),

    /** A caller supplied a short budget on purpose (research, legacy callers). */
    BUDGET("budget"),
}

/** What the car assistant does with a [CarPcTurnOutcome]. */
internal sealed interface CarPcNextAction {
    data class Speak(val text: String) : CarPcNextAction
    object AskOnDevice : CarPcNextAction
}

/** Pure decision: PC outcome to the next car action. */
internal object CarPcFallbackPolicy {

    const val TIMEOUT_REPLY = "Tu PC no respondió a tiempo. Inténtalo de nuevo."

    /** R10h: a silent PC stopped answering; a short budget simply expired. */
    const val STALL_REPLY = "Tu PC dejó de responder. Inténtalo de nuevo."

    fun nextAction(outcome: CarPcTurnOutcome): CarPcNextAction = when (outcome) {
        is CarPcTurnOutcome.Answer -> CarPcNextAction.Speak(outcome.text)
        CarPcTurnOutcome.Unreachable,
        CarPcTurnOutcome.Failed,
        -> CarPcNextAction.AskOnDevice

        is CarPcTurnOutcome.TimedOut -> CarPcNextAction.Speak(
            if (outcome.reason == CarPcTimeoutReason.STALLED) STALL_REPLY else TIMEOUT_REPLY,
        )
    }
}

/**
 * R10g: which stage produced the assistant's final reply, for the
 * content-free turn log. The tokens are fixed words, never owner text.
 */
internal enum class CarAssistantTurnSource(val token: String) {
    DETERMINISTIC("deterministic"),
    LOCAL_INFO("local-info"),
    DIRECT("direct"),
    PC("pc"),
    LOCAL("local"),
}

/** R10g: how one assistant turn ended, for the content-free turn log. */
internal enum class CarAssistantTurnOutcome(val token: String) {
    ANSWER("answer"),
    TIMEOUT("timeout"),
    UNREACHABLE("unreachable"),
    FAILED("failed"),
    DISABLED("disabled"),
    EMPTY("empty"),
}

/**
 * R10g: one content-free line per assistant turn, so a drive log can tell a
 * PC timeout from an on-device answer or an empty reply. Only the fixed
 * source/outcome tokens, the answer's character count and the elapsed time are
 * logged; the driver's words, the answer and any destination never are.
 */
internal object CarAssistantTurnLog {

    fun line(
        source: CarAssistantTurnSource,
        outcome: CarAssistantTurnOutcome,
        chars: Int,
        elapsedMs: Long,
    ): String = "car assistant: source=${source.token} outcome=${outcome.token} " +
        "chars=${chars.coerceAtLeast(0)} elapsedMs=${elapsedMs.coerceAtLeast(0L)}"
}

/** R7f: how one PC turn poll ended, from the phone's point of view. */
internal enum class CarPcPollEnd {
    /** A final answer arrived. */
    ANSWERED,

    /** The turn ended failed or cancelled on the PC (no answer to speak). */
    TURN_ENDED,

    /** The wait stopped without a terminal status (stall, cap or caller budget). */
    TIMED_OUT,

    /** The cockpit job was cancelled (car swipe or orb tap). */
    CANCELLED,
}

/**
 * R7f: whether the phone must ask the PC to cancel the remote turn.
 *
 * Only [CarPcPollEnd.TIMED_OUT] and [CarPcPollEnd.CANCELLED] can leave the
 * agent child running on the PC. [CarPcPollEnd.ANSWERED] and
 * [CarPcPollEnd.TURN_ENDED] are already terminal there, so firing a cancel
 * would only race a 409.
 */
internal object CarPcCancelPolicy {
    fun shouldCancel(end: CarPcPollEnd): Boolean =
        end == CarPcPollEnd.TIMED_OUT || end == CarPcPollEnd.CANCELLED
}

/**
 * R7f: fires one best-effort cancel for a phone agent turn without blocking the
 * caller for long or leaving it cancelled.
 *
 * It runs under [NonCancellable] so a cancelled cockpit job still reaches the
 * PC, capped by [budgetMs] (3 s by default). Network and server errors are
 * swallowed into a "failed" log; only the outcome word is logged, never the
 * prompt or the turn text.
 */
internal class CarPcTurnCanceller(
    private val cancelTurn: suspend (String) -> Boolean,
    private val log: (String) -> Unit = {},
    private val budgetMs: Long = PC_CANCEL_BUDGET_MS,
) {
    suspend fun fire(turnId: String): String {
        val outcome = try {
            val handled = withContext(NonCancellable + Dispatchers.IO) {
                withTimeoutOrNull(budgetMs) { cancelTurn(turnId) }
            }
            when (handled) {
                true -> "sent"
                false -> "unsupported"
                null -> "failed"
            }
        } catch (_: Throwable) {
            "failed"
        }
        log("pc turn cancel: $outcome")
        return outcome
    }

    companion object {
        const val PC_CANCEL_BUDGET_MS = 3_000L
    }
}

/**
 * Shared hands-free assistant brain for Android Auto (voice search and car
 * MessagingStyle reply prompts).
 *
 * Reuses IDUPI's deterministic offline assistant, local phone memory, PC agent
 * (when configured and reachable), and on-device LiteRT-LM / Gemini Nano models
 * so commands work reliably both on mobile data and with zero signal.
 */
object CarAssistantCoordinator {

    private const val TAG = "IdupiCarAssistant"
    private const val FAST_POLL_BACKOFF_MS = 250L
    private const val AI_BRIEFING_BUDGET_MS = 9_000L
    private const val LOCAL_AI_DISABLED_REPLY =
        "Sin conexión con tu PC. La IA local está apagada en Ajustes."
    private const val LOCAL_AI_UNAVAILABLE_REPLY =
        "No hay conexión con tu PC y no hay un modelo local descargado. Descarga un modelo en Ajustes > Alertas."

    private val briefingCacheLock = Any()
    private var cachedBriefingSignature: String? = null
    private var cachedBriefingScript: String? = null

    /**
     * R10h: the shared wait rule. One policy instance is stateless; each turn
     * opens its own session with the clocks captured at start.
     */
    private val livenessPolicy = PcTurnLivenessPolicy()

    private val _lastPrompt = MutableStateFlow<String?>(null)
    val lastPrompt: StateFlow<String?> = _lastPrompt.asStateFlow()

    private val _lastAnswer = MutableStateFlow<String?>(null)
    val lastAnswer: StateFlow<String?> = _lastAnswer.asStateFlow()

    /**
     * Synthesizes an executive spoken driving briefing for [allItems].
     *
     * Groups alerts by conversation, filters driving noise (news/promos/live-location),
     * uses the local on-device LLM (Qwen3 / Gemma4) when ready within a tight 9s
     * cockpit budget with signature caching, and falls back instantaneously to
     * [CarAudioPolicy.buildGroupedBriefingFallback] when offline AI is unavailable.
     */
    suspend fun synthesizeAlertsBriefing(
        allItems: List<com.idupi.app.domain.model.InboxItem>,
        silencedConversations: Set<String> = emptySet(),
    ): String {
        val partition = CarAudioPolicy.partitionDrivingAlerts(allItems, silencedConversations)
        val fallback = CarAudioPolicy.buildGroupedBriefingFallback(partition)
        if (partition.groups.isEmpty()) return fallback

        val signature = CarAudioPolicy.alertsBriefingSignature(partition)
        synchronized(briefingCacheLock) {
            if (signature == cachedBriefingSignature && !cachedBriefingScript.isNullOrBlank()) {
                return cachedBriefingScript!!
            }
        }

        // R7d: the owner can switch the on-device model off from the cockpit;
        // summaries then stay on the deterministic fallback.
        if (!isOnDeviceOfflineAiEnabled()) return fallback

        val gateway = OnDeviceAiProvider.getOrNull() ?: return fallback
        val ready = if (gateway.state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
            gateway.refreshStatus() == OnDeviceAiAvailability.AVAILABLE
        } else {
            gateway.state.value.availability == OnDeviceAiAvailability.AVAILABLE
        }
        if (!ready) return fallback

        val prompt = CarAudioPolicy.buildAiBriefingPrompt(partition)
        val generated = withTimeoutOrNull(AI_BRIEFING_BUDGET_MS) {
            runCatching {
                gateway.answerOfflinePrompt(
                    prompt = prompt,
                    allowDeviceActions = false,
                )
            }.getOrNull()
        }
        val clean = generated?.let { CarAudioPolicy.cleanForCarTts(it, maxChars = 560) }
            ?.takeIf { it.length >= 20 }
            ?: return fallback

        synchronized(briefingCacheLock) {
            cachedBriefingSignature = signature
            cachedBriefingScript = clean
        }
        return clean
    }

    /**
     * R9d: one short suggested reply for an alert the car just read aloud.
     *
     * It reuses the same PC-first, on-device-fallback policy as the rest of
     * the car assistant. A blank result means the dialog must fall back to
     * dictation; it never invents text locally. The message and the result are
     * never logged.
     */
    suspend fun draftReplySuggestion(context: Context, group: CarAlertGroup): String {
        val message = group.newest.summary.ifBlank { group.newest.text }.trim()
        if (message.isEmpty()) return ""
        val prompt = CarReplyDraftPolicy.draftPrompt(
            senderLabel = group.senderLabel,
            appLabel = group.appLabel,
            message = message,
        )
        val generated = askCarText(
            context = context,
            prompt = prompt,
            systemInstruction = CarReplyDraftPolicy.DRAFT_SYSTEM_INSTRUCTION,
        )
        return CarReplyDraftPolicy.normalizeGenerated(generated)
    }

    /**
     * R9d: fixes grammar and speech-to-text errors in a dictated reply without
     * changing its meaning. When both the PC and the local model are
     * unavailable the dictated text is returned unchanged so the driver can
     * still confirm and send it.
     */
    suspend fun cleanDictatedReply(context: Context, dictated: String): String {
        val text = dictated.trim()
        if (text.isEmpty()) return ""
        val prompt = CarReplyDraftPolicy.cleanupPrompt(text)
        val generated = askCarText(
            context = context,
            prompt = prompt,
            systemInstruction = CarReplyDraftPolicy.CLEANUP_SYSTEM_INSTRUCTION,
        )
        return CarReplyDraftPolicy.normalizeGenerated(generated).ifBlank { text }
    }

    /**
     * R10f: one vehicle research turn. Only the PC agent can browse the web,
     * so there is no on-device fallback: without a reachable PC the owner gets
     * [VehicleResearchOutcome.UNREACHABLE]. [budgetMs] goes straight to the
     * poll, which is what a real web search needs (about two minutes).
     *
     * The prompt and the reply are never logged: only the outcome token is.
     */
    internal suspend fun askResearchTurn(
        context: Context,
        prompt: String,
        budgetMs: Long = VehicleResearchPolicy.BUDGET_MS,
    ): VehicleResearchTurn {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            val invalid = VehicleResearchTurn(VehicleResearchOutcome.INVALID)
            logResearchOutcome(invalid)
            return invalid
        }
        val turn = try {
            when (
                val pc = askPcAgentIfReachable(
                    context = context.applicationContext,
                    prompt = cleanPrompt,
                    budgetMs = budgetMs,
                    useMemoryContext = false,
                )
            ) {
                is CarPcTurnOutcome.Answer -> pc.text.trim()
                    .takeIf { it.isNotEmpty() }
                    ?.let { VehicleResearchTurn(VehicleResearchOutcome.OK, it) }
                    ?: VehicleResearchTurn(VehicleResearchOutcome.INVALID)

                CarPcTurnOutcome.Unreachable ->
                    VehicleResearchTurn(VehicleResearchOutcome.UNREACHABLE)

                CarPcTurnOutcome.Failed ->
                    VehicleResearchTurn(VehicleResearchOutcome.INVALID)

                is CarPcTurnOutcome.TimedOut ->
                    VehicleResearchTurn(VehicleResearchOutcome.TIMEOUT)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            VehicleResearchTurn(VehicleResearchOutcome.UNREACHABLE)
        }
        logResearchOutcome(turn)
        return turn
    }

    /**
     * R10f: the research text alone, or null on unreachable, failed or
     * timeout. Callers that must tell those apart use [askResearchTurn].
     */
    internal suspend fun askResearchText(
        context: Context,
        prompt: String,
        budgetMs: Long = VehicleResearchPolicy.BUDGET_MS,
    ): String? = askResearchTurn(context, prompt, budgetMs).text

    private fun logResearchOutcome(turn: VehicleResearchTurn) {
        Log.i(TAG, "vehicle research: ${turn.outcome.token}")
    }

    /**
     * R9d: the shared PC-first text turn for the reply dialog. The local model
     * runs only when the PC is unreachable or failed, matching [handlePrompt].
     */
    private suspend fun askCarText(
        context: Context,
        prompt: String,
        systemInstruction: String,
    ): String {
        val appContext = context.applicationContext
        return try {
            when (val pc = askPcAgentIfReachable(appContext, prompt)) {
                is CarPcTurnOutcome.Answer -> pc.text
                CarPcTurnOutcome.Unreachable,
                CarPcTurnOutcome.Failed,
                -> if (isOnDeviceOfflineAiEnabled()) {
                    askOnDeviceAi(
                        prompt = prompt,
                        enabled = true,
                        extraSystemInstruction = systemInstruction,
                    ).orEmpty()
                } else {
                    ""
                }

                is CarPcTurnOutcome.TimedOut -> ""
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.w(TAG, "reply text turn failed: ${error.javaClass.simpleName}")
            ""
        }
    }

    /** Sends a voice reply to an open messaging conversation captured by Alertas. */
    fun replyToAlert(context: Context, conversationKey: String, replyText: String): CarReplyOutcome {
        val clean = replyText.trim()
        if (clean.isEmpty()) {
            return CarReplyOutcome(sent = false, message = "No se recibió texto para responder.")
        }
        val sent = ReplyActionRegistry.send(context.applicationContext, conversationKey, clean)
        return if (sent) {
            CarReplyOutcome(sent = true, message = "Respuesta enviada.")
        } else {
            CarReplyOutcome(
                sent = false,
                message = "No se pudo responder porque la notificación original ya no está activa.",
            )
        }
    }

    /**
     * Executes a spoken command or question from Android Auto / IDUCar and returns
     * a concise Spanish reply. When [fromRemoteBridge] is true (requests arriving
     * from a paired AI Box over local Wi-Fi), privileged phone-control actions
     * (accessibility executor, microphone recording, and destructive memory wipes)
     * are strictly blocked. [allowRouteDirective] adds the car-only `RUTA:`
     * system line so the local model can hand a destination to the own route;
     * [agentInstruction] is the trusted contract sent with the PC turn (the car
     * action contract), never spoken and never stored.
     */
    internal suspend fun handlePrompt(
        context: Context,
        rawPrompt: String,
        fromRemoteBridge: Boolean = false,
        allowRouteDirective: Boolean = false,
        agentInstruction: String? = null,
        onPcOutcome: ((CarPcTurnOutcome) -> Unit)? = null,
        onPcTurn: ((PhoneAgentTurn) -> Unit)? = null,
    ): String {
        val startedAt = SystemClock.elapsedRealtime()
        var turnSource = CarAssistantTurnSource.DETERMINISTIC
        var turnOutcome = CarAssistantTurnOutcome.ANSWER
        fun logTurn(chars: Int) {
            Log.i(
                TAG,
                CarAssistantTurnLog.line(
                    source = turnSource,
                    outcome = turnOutcome,
                    chars = chars,
                    elapsedMs = SystemClock.elapsedRealtime() - startedAt,
                ),
            )
        }

        val prompt = rawPrompt.trim()
        if (prompt.isEmpty()) {
            turnOutcome = CarAssistantTurnOutcome.EMPTY
            logTurn(0)
            return "No entendí la consulta. Inténtalo de nuevo."
        }
        _lastPrompt.value = prompt

        val appContext = context.applicationContext
        val repo = PhoneMemoryProvider.getOrNull()
        val onDeviceEnabled = isOnDeviceOfflineAiEnabled()

        // Stage 0: Explicit memory & conversation lifecycle commands (Save, Recall, Forget, NewChat, CompactNow).
        val memoryCmd = PhoneMemoryPolicy.matchMemoryCommand(prompt)
        if (memoryCmd != null) {
            if (fromRemoteBridge && (memoryCmd is MemoryCommand.ForgetAll || memoryCmd is MemoryCommand.Forget)) {
                val refusal =
                    "Por seguridad, borrar recuerdos solo está permitido directamente desde tu teléfono."
                logTurn(refusal.length)
                return refusal
            }
            val reply = executeMemoryCommand(memoryCmd, repo)
            val clean = CarAudioPolicy.cleanForCarTts(reply)
            _lastAnswer.value = clean
            if (memoryCmd !is MemoryCommand.NewChat) {
                runCatching { repo?.recordTurn(prompt, clean, source = "android-auto") }
            }
            if (clean.isBlank()) turnOutcome = CarAssistantTurnOutcome.EMPTY
            logTurn(clean.length)
            return clean
        }

        val answer = try {
            // Stage 1: Deterministic offline personal assistant (instant, zero latency).
            val assistantIntent = OfflineAssistantPolicy.match(prompt)
            val deterministic = assistantIntent?.let {
                executeCarAssistantIntent(appContext, it, fromRemoteBridge = fromRemoteBridge)
            }
            if (deterministic != null) {
                deterministic
            } else {
                // Stage 2: Instant local time/date or direct phone system control.
                val localInfo = OfflinePhoneActionPolicy.matchLocalInfoReply(prompt)
                val executor = if (fromRemoteBridge) null else IdupiAccessibilityService.activeExecutor
                val direct = if (localInfo == null && !fromRemoteBridge) {
                    OfflinePhoneActionPolicy.matchDirectCommand(prompt)
                } else {
                    null
                }
                when {
                    localInfo != null -> {
                        turnSource = CarAssistantTurnSource.LOCAL_INFO
                        localInfo
                    }
                    direct != null && executor != null -> {
                        turnSource = CarAssistantTurnSource.DIRECT
                        val outcome = executor.executeOwnerLocalCommand(direct.command)
                        OfflinePhoneActionPolicy.formatCommandOutcome(direct.command, outcome)
                    }
                    else -> {
                        // Stage 3 (R7e/R10h): the PC gets the long, liveness-waited
                        // turn with the caller's instruction block. Only an
                        // unreachable or failed PC may load the on-device model;
                        // a stalled or capped one gets its line.
                        val pcOutcome = askPcAgentIfReachable(
                            context = appContext,
                            prompt = prompt,
                            systemInstruction = agentInstruction,
                            onTurnUpdate = onPcTurn,
                        )
                        runCatching { onPcOutcome?.invoke(pcOutcome) }
                        when (val next = CarPcFallbackPolicy.nextAction(pcOutcome)) {
                            is CarPcNextAction.Speak -> {
                                turnSource = CarAssistantTurnSource.PC
                                turnOutcome = if (pcOutcome is CarPcTurnOutcome.TimedOut) {
                                    CarAssistantTurnOutcome.TIMEOUT
                                } else {
                                    CarAssistantTurnOutcome.ANSWER
                                }
                                next.text
                            }
                            CarPcNextAction.AskOnDevice -> {
                                turnSource = CarAssistantTurnSource.LOCAL
                                val local = askOnDeviceAi(
                                    prompt = prompt,
                                    enabled = onDeviceEnabled,
                                    extraSystemInstruction = if (allowRouteDirective) {
                                        IduCarNavRouteHandoff.SYSTEM_INSTRUCTION
                                    } else {
                                        null
                                    },
                                )
                                if (local == null) {
                                    turnOutcome = if (onDeviceEnabled) {
                                        CarAssistantTurnOutcome.UNREACHABLE
                                    } else {
                                        CarAssistantTurnOutcome.DISABLED
                                    }
                                    if (onDeviceEnabled) {
                                        LOCAL_AI_UNAVAILABLE_REPLY
                                    } else {
                                        LOCAL_AI_DISABLED_REPLY
                                    }
                                } else {
                                    local
                                }
                            }
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            Log.w(TAG, "car assistant turn failed: ${error.javaClass.simpleName}")
            turnOutcome = CarAssistantTurnOutcome.FAILED
            "No se pudo completar la consulta en este momento."
        }

        val cleanAnswer = CarAudioPolicy.cleanForCarTts(answer)
        if (cleanAnswer.isBlank()) turnOutcome = CarAssistantTurnOutcome.EMPTY
        _lastAnswer.value = cleanAnswer
        runCatching { repo?.recordTurn(prompt, cleanAnswer, source = "android-auto") }
        logTurn(cleanAnswer.length)
        return cleanAnswer
    }

    private fun executeMemoryCommand(
        cmd: MemoryCommand,
        repo: com.idupi.app.data.phone.memory.PhoneMemoryRepository?,
    ): String = when (cmd) {
        is MemoryCommand.Save -> {
            repo?.saveMemory(
                content = cmd.content,
                topicKey = cmd.topicKey,
                category = cmd.category,
                pinned = cmd.pinned,
            )
            "Listo, guardado en tu memoria: ${cmd.content}."
        }
        is MemoryCommand.Recall -> {
            val found = repo?.recallMemories(cmd.query).orEmpty()
            if (found.isEmpty()) {
                "No tengo recuerdos guardados sobre eso todavía."
            } else {
                "Esto tengo guardado en tu memoria: " + found.joinToString(". ") { it.content } + "."
            }
        }
        is MemoryCommand.Forget -> {
            val removed = repo?.forgetMemories(cmd.query) ?: 0
            when (removed) {
                0 -> "No encontré recuerdos que coincidan con eso."
                1 -> "Olvidé 1 recuerdo guardado."
                else -> "Olvidé $removed recuerdos guardados."
            }
        }
        MemoryCommand.ForgetAll -> {
            val removed = repo?.clearAllMemories() ?: 0
            if (removed == 0) "Tu memoria ya estaba vacía." else "Memoria borrada."
        }
        MemoryCommand.NewChat -> {
            repo?.startNewConversation()
            "Nueva conversación iniciada. Tu memoria guardada sigue intacta."
        }
        MemoryCommand.CompactNow -> {
            repo?.compactConversationNow()
            "Conversación compactada."
        }
    }

    private suspend fun executeCarAssistantIntent(
        context: Context,
        intent: OfflineAssistantIntent,
        fromRemoteBridge: Boolean = false,
    ): String? {
        val repo = PhoneMemoryProvider.getOrNull()
        val executor = if (fromRemoteBridge) null else IdupiAccessibilityService.activeExecutor
        return when (intent) {
            OfflineAssistantIntent.StartRecording -> if (fromRemoteBridge) {
                "Usa el botón Grabar directamente en la pantalla del auto para notas de voz locales."
            } else {
                withContext(Dispatchers.IO) { OfflineVoiceRecorder.start(context).message }
            }
            OfflineAssistantIntent.StopRecording -> if (fromRemoteBridge) {
                "Usa el botón Parar directamente en la pantalla del auto."
            } else {
                withContext(Dispatchers.IO) { OfflineVoiceRecorder.stop(context).message }
            }
            OfflineAssistantIntent.RecordingStatus -> OfflineVoiceRecorder.statusMessage()
            is OfflineAssistantIntent.SaveNote -> {
                val (topicKey, _) = PhoneMemoryPolicy.inferTopicKeyAndCategory(intent.text)
                val noteKey = if (topicKey.startsWith("profile/")) {
                    topicKey
                } else {
                    "note/${PhoneMemoryPolicy.normalize(intent.text).split(' ').take(4).joinToString("-").ifBlank { "nota" }}-${intent.text.hashCode().toUInt().toString(16).take(6)}"
                }
                repo?.saveMemory(
                    content = intent.text,
                    topicKey = noteKey,
                    category = PhoneMemoryEntry.CATEGORY_NOTE,
                    pinned = true,
                )
                "Nota guardada: ${intent.text}."
            }
            OfflineAssistantIntent.ListNotes -> OfflineAssistantPolicy.formatStoredItems(
                memories = repo?.snapshot()?.memories.orEmpty(),
                remindersOnly = false,
            )
            OfflineAssistantIntent.ListReminders -> OfflineAssistantPolicy.formatStoredItems(
                memories = repo?.snapshot()?.memories.orEmpty(),
                remindersOnly = true,
            )
            is OfflineAssistantIntent.DirectMemoryRecall -> OfflineAssistantPolicy.answerDirectMemoryRecall(
                intent = intent,
                memories = repo?.snapshot()?.memories.orEmpty(),
            )
            is OfflineAssistantIntent.OpenMaps -> {
                if (executor == null) {
                    "Activa el servicio de accesibilidad de IDUPI para abrir mapas desde el auto."
                } else {
                    val query = intent.query
                    val cmd = if (query.isNullOrBlank()) {
                        PhoneCommand.OpenApp("car-offline", null, "mapa")
                    } else {
                        PhoneCommand.SystemControl(
                            id = "car-offline",
                            expiresAt = null,
                            action = SystemAction.OPEN_URL,
                            value = OfflineAssistantPolicy.buildGeoUri(query),
                        )
                    }
                    val outcome = executor.executeOwnerLocalCommand(cmd)
                    if (outcome.ok) {
                        if (query.isNullOrBlank()) "Abriendo mapas."
                        else "Abriendo mapas con indicaciones hacia $query."
                    } else {
                        OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                    }
                }
            }
            OfflineAssistantIntent.OpenStopwatch -> {
                if (executor == null) {
                    "Activa el servicio de accesibilidad de IDUPI para abrir el cronómetro."
                } else {
                    val cmd = PhoneCommand.OpenApp("car-offline", null, "cronometro")
                    val outcome = executor.executeOwnerLocalCommand(cmd)
                    if (outcome.ok) "Abriendo el cronómetro." else OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                }
            }
            is OfflineAssistantIntent.SetAlarm -> {
                val hhmm = String.format(Locale.US, "%02d:%02d", intent.hour24, intent.minute)
                if (executor == null) {
                    "Activa el servicio de accesibilidad de IDUPI para programar alarmas desde el auto."
                } else {
                    val cmd = PhoneCommand.SystemControl(
                        id = "car-offline",
                        expiresAt = null,
                        action = SystemAction.ALARM,
                        value = hhmm,
                        label = intent.label,
                    )
                    val outcome = executor.executeOwnerLocalCommand(cmd)
                    if (outcome.ok) "Alarma programada para las $hhmm." else OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                }
            }
            is OfflineAssistantIntent.SetTimer -> {
                val mins = intent.seconds / 60
                val remSecs = intent.seconds % 60
                val minWord = if (mins == 1) "minuto" else "minutos"
                val secWord = if (remSecs == 1) "segundo" else "segundos"
                val durationLabel = when {
                    mins > 0 && remSecs > 0 -> "$mins $minWord y $remSecs $secWord"
                    mins > 0 -> "$mins $minWord"
                    else -> "$remSecs $secWord"
                }
                if (!intent.label.isNullOrBlank() && intent.label != "Recordatorio") {
                    repo?.saveMemory(
                        content = "Recordatorio: ${intent.label} (en $durationLabel)",
                        topicKey = "reminder/${PhoneMemoryPolicy.normalize(intent.label).split(' ').take(3).joinToString("-").ifBlank { "timer" }}-${intent.seconds}",
                        category = PhoneMemoryEntry.CATEGORY_NOTE,
                        pinned = true,
                    )
                }
                if (executor == null) {
                    "Recordatorio guardado para $durationLabel. Activa accesibilidad de IDUPI para iniciar el temporizador del reloj."
                } else {
                    val cmd = PhoneCommand.SystemControl(
                        id = "car-offline",
                        expiresAt = null,
                        action = SystemAction.TIMER,
                        value = intent.seconds.toString(),
                        label = intent.label,
                    )
                    val outcome = executor.executeOwnerLocalCommand(cmd)
                    if (outcome.ok) "Temporizador iniciado de $durationLabel." else OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                }
            }
            is OfflineAssistantIntent.ScheduleEvent -> {
                // Driving-safe: persist reminder locally without popping a phone form over Android Auto.
                val summaryText = "${if (intent.isReminder) "Recordatorio" else "Agenda"}: ${intent.title} (${intent.dateTimeLabel})"
                repo?.saveMemory(
                    content = summaryText,
                    topicKey = "reminder/${PhoneMemoryPolicy.normalize(intent.title).split(' ').take(3).joinToString("-").ifBlank { "evento" }}-${(intent.startMillis / 60_000L).toString(16)}",
                    category = PhoneMemoryEntry.CATEGORY_NOTE,
                    pinned = true,
                )
                "Guardado en tu memoria de recordatorios: ${intent.title}, ${intent.dateTimeLabel}."
            }
        }
    }

    /**
     * R7d: the cockpit Ajustes switch. Defaults to ON when the store cannot be
     * read, matching [InboxSettings.onDeviceOfflineAiEnabled].
     */
    private suspend fun isOnDeviceOfflineAiEnabled(): Boolean = try {
        SettingsProvider.repository.inboxSettings.first().onDeviceOfflineAiEnabled
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Throwable) {
        true
    }

    /**
     * R7e/R10h: one PC agent turn with a typed outcome and a liveness-based
     * wait.
     *
     * Configure/connection failures and a rejected start are [Unreachable].
     * Once the turn exists, `budgetMs == null` (the car assistant default)
     * waits while the turn is non-terminal and the newest signal is younger
     * than [PcTurnLivenessPolicy.STALL_MS]; the absolute cap mirrors the
     * server's turn timeout. A caller that truly needs a short cap (the
     * vehicle research turn) passes [budgetMs] explicitly. Every stop is
     * [TimedOut] with the reason, never a local-model fallback. A started turn
     * that ends failed or cancelled is [Failed]. [useMemoryContext] is false
     * for stateless prompts so they never enter the phone agent's conversation
     * or memory. [systemInstruction] is the caller's trusted contract for this
     * turn; [onTurnUpdate] observes each polled turn (step count, liveness)
     * without exposing its text.
     *
     * R7f: when the wait stops or the cockpit job is cancelled while the turn
     * may still be running, the PC is asked to cancel it
     * ([CarPcTurnCanceller]); a turn the poll saw finish is never cancelled.
     */
    private suspend fun askPcAgentIfReachable(
        context: Context,
        prompt: String,
        budgetMs: Long? = null,
        useMemoryContext: Boolean = true,
        systemInstruction: String? = null,
        onTurnUpdate: ((PhoneAgentTurn) -> Unit)? = null,
    ): CarPcTurnOutcome {
        val configured = runCatching {
            IduPiClientProvider.configureFromStorage(context)
        }.getOrDefault(false)
        if (!configured) return CarPcTurnOutcome.Unreachable
        val client = runCatching { IduPiClientProvider.client }.getOrNull()
            ?: return CarPcTurnOutcome.Unreachable
        val memCtx = if (useMemoryContext) {
            PhoneMemoryProvider.getOrNull()?.buildPromptContext(prompt)
        } else {
            null
        }

        val start = try {
            client.startPhoneAgentTurn(
                text = prompt,
                conversationId = memCtx?.conversationId,
                compactedSummary = memCtx?.compactedSummary?.ifBlank { null },
                memoryContext = memCtx?.agentContextText?.ifBlank { null },
                systemInstruction = systemInstruction?.ifBlank { null },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            return CarPcTurnOutcome.Unreachable
        }

        val turnId = (start as? PhoneAgentTurnStartResult.Started)?.turn?.id
            ?: return CarPcTurnOutcome.Unreachable

        // R7f: a cockpit cancel, a stall or the absolute cap must also kill
        // the remote turn. Fire-and-forget, NonCancellable with a 3 s cap, so
        // the UI never waits and a swipe still reaches the PC.
        val canceller = CarPcTurnCanceller(
            cancelTurn = { id -> client.cancelPhoneAgentTurn(id) },
            log = { line -> Log.i(TAG, line) },
        )

        val budget = budgetMs
        val liveness = if (budget == null) livenessPolicy.start() else null
        val turnStartedAt = SystemClock.elapsedRealtime()
        var lastTurn: PhoneAgentTurn? = null
        suspend fun settleTimeout(reason: CarPcTimeoutReason): CarPcTurnOutcome {
            if (CarPcCancelPolicy.shouldCancel(CarPcPollEnd.TIMED_OUT)) {
                canceller.fire(turnId)
            }
            return CarPcTurnOutcome.TimedOut(reason)
        }

        return try {
            while (true) {
                currentCoroutineContext().ensureActive()
                if (liveness != null) {
                    when (liveness.decide(lastTurn)) {
                        PcTurnLivenessPolicy.Decision.CAPPED ->
                            return settleTimeout(CarPcTimeoutReason.CAPPED)

                        PcTurnLivenessPolicy.Decision.STALLED ->
                            return settleTimeout(CarPcTimeoutReason.STALLED)

                        PcTurnLivenessPolicy.Decision.CONTINUE -> Unit
                    }
                } else if (SystemClock.elapsedRealtime() - turnStartedAt >= budget!!) {
                    return settleTimeout(CarPcTimeoutReason.BUDGET)
                }

                val pollStartMs = SystemClock.elapsedRealtime()
                val updated = try {
                    client.getPhoneAgentTurn(id = turnId, waitSeconds = 5)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    return CarPcTurnOutcome.Unreachable
                }
                lastTurn = updated
                if (onTurnUpdate != null) {
                    runCatching { onTurnUpdate(updated) }
                }
                when (updated.status) {
                    PhoneAgentTurnStatus.DONE -> {
                        val text = updated.answer?.trim()?.takeIf { it.isNotEmpty() }
                        return if (text != null) {
                            CarPcTurnOutcome.Answer(text)
                        } else {
                            CarPcTurnOutcome.Failed
                        }
                    }

                    PhoneAgentTurnStatus.FAILED,
                    PhoneAgentTurnStatus.CANCELLED,
                    -> return CarPcTurnOutcome.Failed

                    else -> {
                        if (SystemClock.elapsedRealtime() - pollStartMs < FAST_POLL_BACKOFF_MS) {
                            delay(FAST_POLL_BACKOFF_MS)
                        }
                    }
                }
            }
            @Suppress("UNREACHABLE_CODE")
            CarPcTurnOutcome.Failed
        } catch (cancelled: CancellationException) {
            // The cockpit job died (swipe/orb/new question) before any
            // terminal status.
            if (CarPcCancelPolicy.shouldCancel(CarPcPollEnd.CANCELLED)) {
                canceller.fire(turnId)
            }
            throw cancelled
        }
    }

    private suspend fun askOnDeviceAi(
        prompt: String,
        enabled: Boolean,
        extraSystemInstruction: String?,
    ): String? {
        if (!enabled) return null
        val gateway = OnDeviceAiProvider.getOrNull() ?: return null
        val availability = gateway.state.value.availability
        val ready = if (availability == OnDeviceAiAvailability.UNKNOWN) {
            gateway.refreshStatus() == OnDeviceAiAvailability.AVAILABLE
        } else {
            availability == OnDeviceAiAvailability.AVAILABLE
        }
        if (!ready) return null

        // The car never keeps the local model resident: release it after every
        // answer, failure or cancel, so it cannot keep heating the phone.
        return try {
            askLoadedOnDeviceAi(gateway, prompt, extraSystemInstruction)
        } finally {
            withContext(NonCancellable) {
                runCatching { gateway.releaseNow() }
                    .onFailure { Log.w(TAG, "on-device release failed: ${it.javaClass.simpleName}") }
            }
        }
    }

    private suspend fun askLoadedOnDeviceAi(
        gateway: OnDeviceAiGateway,
        prompt: String,
        extraSystemInstruction: String?,
    ): String? {
        val memCtx = PhoneMemoryProvider.getOrNull()?.buildPromptContext(prompt)
        val includeAlerts = OfflinePhoneActionPolicy.shouldIncludeAlertsContext(prompt)
        val alertsContext = if (includeAlerts) {
            val silenced = try {
                SettingsProvider.repository.inboxSettings.first().silencedConversations
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                emptySet()
            }
            val rawNotices = try {
                InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                emptyList()
            }
            val openNotices = CarAudioPolicy.prioritizeOpenAlerts(rawNotices, silenced)
            OnDeviceSummaryPolicy.formatRecentAlertsContext(openNotices).ifBlank { null }
        } else {
            null
        }

        val rawReply = gateway.answerOfflinePrompt(
            prompt = prompt,
            recentAlertsContext = alertsContext,
            conversationHistory = memCtx?.recentTurns?.map { it.user to it.assistant }.orEmpty(),
            compactedSummary = memCtx?.compactedSummary?.ifBlank { null },
            memoryContext = memCtx?.agentContextText?.ifBlank { null },
            allowDeviceActions = false,
            extraSystemInstruction = extraSystemInstruction,
        ) ?: return null

        val extracted = if (alertsContext == null) {
            PhoneMemoryPolicy.extractModelMemoriesAndCleanReply(rawReply)
        } else {
            null
        }
        if (extracted != null && extracted.memories.isNotEmpty()) {
            PhoneMemoryProvider.getOrNull()?.saveMemories(extracted.memories)
        }
        return extracted?.cleanReply?.ifBlank { rawReply } ?: rawReply
    }
}
