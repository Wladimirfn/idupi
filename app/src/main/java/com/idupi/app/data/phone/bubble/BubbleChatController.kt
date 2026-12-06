package com.idupi.app.data.phone.bubble

import com.idupi.app.data.phone.approval.OwnerTurnRegistry
import com.idupi.app.data.phone.memory.ConversationTurn
import com.idupi.app.data.phone.memory.MemoryCommand
import com.idupi.app.data.phone.memory.PhoneMemoryPolicy
import com.idupi.app.data.phone.memory.PhoneMemoryRepository
import com.idupi.app.data.phone.project.ProjectIntent
import com.idupi.app.data.phone.project.ProjectIntentParser
import com.idupi.app.data.phone.project.ProjectOpenAction
import com.idupi.app.data.phone.project.ProjectOpenDecision
import com.idupi.app.data.phone.project.ProjectOpenFlow
import com.idupi.app.data.phone.project.ProjectOpenState
import com.idupi.app.data.phone.project.ProjectOpenStep
import com.idupi.app.data.phone.project.ProjectTarget
import com.idupi.app.domain.model.PhoneAgentTurn
import com.idupi.app.domain.model.PhoneAgentTurnStartResult
import com.idupi.app.domain.model.PhoneAgentTurnStatus
import com.idupi.app.domain.model.TerminalAgentPreferences
import com.idupi.app.domain.repository.IduPiClientSource
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

/** What a bubble line is: the owner's request, a server step, or the answer. */
enum class BubbleMessageRole { OWNER, STEP, ANSWER, ERROR }

data class BubbleChatMessage(
    val role: BubbleMessageRole,
    val text: String,
)

/** Where the active request is in its lifecycle. */
enum class BubbleChatPhase { IDLE, SENDING, RUNNING, DONE, FAILED }

/**
 * The pick list of the "quiero avanzar en un proyecto" flow (G2): one compact
 * question with one-tap options, rendered by the bubble panel above the input.
 */
data class BubbleProjectPrompt(
    val step: ProjectOpenStep,
    val title: String,
    val hint: String,
    val options: List<String>,
    val busy: Boolean = false,
    val allowRedetect: Boolean = false,
)

/**
 * Everything the expanded panel renders. Messages accumulate for the life of
 * the bubble, so the owner can still read the previous answer after sending a
 * new request; [phase] describes only the active turn.
 */
data class BubbleChatState(
    val messages: List<BubbleChatMessage> = emptyList(),
    val phase: BubbleChatPhase = BubbleChatPhase.IDLE,
    val canRetry: Boolean = false,
    val lastRequest: String = "",
    /** Active project pick list; null outside the G2 flow. */
    val projectPrompt: BubbleProjectPrompt? = null,
) {
    val isBusy: Boolean
        get() = phase == BubbleChatPhase.SENDING || phase == BubbleChatPhase.RUNNING

    /** "Pensando…" while the PC works, null otherwise. */
    fun statusLine(): String? =
        if (isBusy) BubbleChatController.MESSAGE_THINKING else null
}

/**
 * Bubble chat reducer (phone-bubble T6): one owner request becomes a POST,
 * then a long poll of that turn until a terminal status. It is deliberately
 * Android-free so the whole flow is unit-testable against the fake client.
 *
 * [scope] is injected (production uses an IO scope, tests a TestScope), which
 * keeps the poll retry on virtual time. [close] cancels the poll when the panel
 * is minimized; [resume] follows the same turn again when it reopens, so a
 * minimized bubble does not lose an answer that is still running on the PC.
 *
 * The controller also owns the phone-local half of T18: a turn it starts is
 * registered in [OwnerTurnRegistry] until it reaches a terminal status, the
 * panel closes or a new request supersedes it. The approval gate uses that to
 * accept the messaging steps the server auto-approved for this same turn.
 */
class BubbleChatController(
    private val clientSource: IduPiClientSource,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val pollWaitSeconds: Int = DEFAULT_POLL_WAIT_SECONDS,
    private val retryDelayMillis: Long = DEFAULT_RETRY_DELAY_MS,
    private val isOfflineAiReady: suspend (String) -> Boolean = { false },
    private val offlineResponder: (suspend (String) -> String?)? = null,
    private val localInstantResponder: (suspend (String) -> String?)? = null,
    private val memoryRepository: PhoneMemoryRepository? = null,
    private val projectAgentPreferences: suspend () -> TerminalAgentPreferences = { TerminalAgentPreferences() },
    /** P3: server terminal default; replaces the local global when available. */
    private val serverTerminalAgentId: suspend () -> String? = { null },
    private val projectTargetMemory: () -> ProjectTarget? = { null },
    private val rememberProjectTarget: (ProjectTarget) -> Unit = {},
    private val openPhoneTerminal: (String) -> Unit = {},
) {

    private val _state = MutableStateFlow(loadInitialState(memoryRepository))
    val state: StateFlow<BubbleChatState> = _state.asStateFlow()

    private var turnJob: Job? = null
    private var memoryResetJob: Job? = null
    private var projectJob: Job? = null
    private val stateLock = Any()
    private val turnEpoch = AtomicLong(0L)

    /** Guided project flow (G2); null outside it. Guarded by [stateLock]. */
    @Volatile
    private var projectFlow: ProjectOpenState? = null

    /** Last turn observed, so [resume] can follow it after [close]. */
    @Volatile
    private var lastTurn: PhoneAgentTurn? = null

    private var activeTurnId: String? = null
    private var renderedSteps = 0
    private var answerRendered = false
    private var errorRendered = false

    /**
     * Turn id registered in [OwnerTurnRegistry] on behalf of this controller
     * (phone-bubble, T18). Written from the poll coroutine and read by [close],
     * which may run on the main thread.
     */
    @Volatile
    private var registeredTurnId: String? = null

    /** Sends one request. Blank text and a busy turn are no-ops. */
    fun send(text: String) {
        val request = text.trim()
        if (request.isEmpty() || _state.value.isBusy) return
        // G2: while the project pick list is open, a typed or dictated answer
        // advances it ("el segundo", a project name, "en el PC"). Anything the
        // flow does not recognize is a fresh request and closes the list.
        val active = projectFlow
        if (active != null) {
            if (active.busy) return
            val decision = ProjectOpenFlow.answer(active, request)
            if (decision != null) {
                _state.update {
                    it.copy(
                        messages = it.messages + BubbleChatMessage(BubbleMessageRole.OWNER, request),
                    )
                }
                applyProjectDecision(decision, turnEpoch.get())
                return
            }
            clearProjectFlow()
        }
        start(request)
    }

    /** Re-sends the last request after a failure. */
    fun retry() {
        val request = _state.value.lastRequest
        if (request.isNotBlank() && !_state.value.isBusy) start(request)
    }

    /**
     * Cancels the long poll. The server turn keeps running; [resume] reattaches
     * to it when the owner opens the panel again. The turn stops being an
     * approver on this phone until then (T18).
     */
    fun close() {
        synchronized(stateLock) {
            turnEpoch.incrementAndGet()
            unregisterTurn()
            turnJob?.cancel()
            turnJob = null
        }
        if (_state.value.isBusy) _state.update { it.copy(phase = BubbleChatPhase.IDLE) }
    }

    /** Starts a fresh conversation boundary while keeping durable phone memories intact. */
    fun startNewConversation() {
        synchronized(stateLock) {
            turnEpoch.incrementAndGet()
            unregisterTurn()
            turnJob?.cancel()
            turnJob = null
            projectJob?.cancel()
            projectJob = null
            projectFlow = null
            lastTurn = null
            activeTurnId = null
            renderedSteps = 0
            answerRendered = false
            errorRendered = false
        }
        _state.value = BubbleChatState()
        val repo = memoryRepository
        if (repo != null) {
            val previousReset = memoryResetJob
            memoryResetJob = scope.launch {
                previousReset?.join()
                repo.startNewConversation()
            }
        }
    }

    /** Reattaches to the last turn when the panel reopens mid-request. */
    fun resume() {
        val turn = lastTurn ?: return
        if (!PhoneAgentTurnStatus.isActive(turn.status)) return
        if (turnJob?.isActive == true) return
        val epoch = turnEpoch.incrementAndGet()
        turnJob = scope.launch {
            memoryResetJob?.join()
            val expectedConvId = memoryRepository?.conversationId()
            if (turnEpoch.get() != epoch) return@launch
            registerTurn(turn.id, epoch)
            follow(turn, epoch, expectedConvId)
        }
    }

    private fun start(text: String) {
        val epoch = synchronized(stateLock) {
            val nextEpoch = turnEpoch.incrementAndGet()
            turnJob?.cancel()
            projectJob?.cancel()
            // A new request supersedes the previous turn on the server too, so the
            // old id must stop authorizing anything here and resume() must not
            // reattach to an older server turn after an offline answer finishes.
            unregisterTurn()
            lastTurn = null
            activeTurnId = null
            renderedSteps = 0
            answerRendered = false
            errorRendered = false
            projectFlow = null
            nextEpoch
        }
        _state.update {
            it.copy(
                messages = it.messages + BubbleChatMessage(BubbleMessageRole.OWNER, text),
                phase = BubbleChatPhase.SENDING,
                canRetry = false,
                lastRequest = text,
                projectPrompt = null,
            )
        }
        // G2: deterministic intent before the agent. "Quiero avanzar en un
        // proyecto" never reaches the PC agent; it opens the pick list.
        // A generic phrasing ("sigamos con X") only opens a project when X is
        // one of the owner's projects; otherwise it goes to the agent below.
        val projectIntent = ProjectIntentParser.parse(text)
        if (projectIntent is ProjectIntent.Open) {
            turnJob = scope.launch {
                memoryResetJob?.join()
                yield()
                if (turnEpoch.get() != epoch) return@launch
                val known = if (projectIntent.explicit) knownProjects else projectsForGate()
                if (turnEpoch.get() != epoch) return@launch
                if (ProjectIntentParser.shouldOpen(projectIntent, known)) {
                    handleProjectIntent(projectIntent, epoch)
                } else {
                    routeNonProject(text, epoch)
                }
            }
            return
        }
        routeNonProject(text, epoch)
    }

    /** Memory commands, the offline responder and the PC agent (everything but G2). */
    private fun routeNonProject(text: String, epoch: Long) {
        val repo = memoryRepository
        val memoryCommand = if (repo != null) PhoneMemoryPolicy.matchMemoryCommand(text) else null
        if (repo != null && memoryCommand != null) {
            turnJob = scope.launch {
                memoryResetJob?.join()
                yield()
                if (turnEpoch.get() != epoch) return@launch
                handleMemoryCommand(repo, memoryCommand, epoch)
            }
            return
        }
        turnJob = scope.launch {
            memoryResetJob?.join()
            currentCoroutineContext().ensureActive()
            if (turnEpoch.get() != epoch) return@launch
            val memCtx = repo?.buildPromptContext(text)
            val expectedConvId = memCtx?.conversationId
            val instant = if (localInstantResponder != null) {
                try {
                    localInstantResponder.invoke(text)?.trim()?.takeIf { it.isNotEmpty() }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
            } else {
                null
            }
            currentCoroutineContext().ensureActive()
            if (instant != null) {
                val applied = synchronized(stateLock) {
                    if (turnEpoch.get() != epoch) return@synchronized false
                    answerRendered = true
                    true
                }
                if (!applied) return@launch
                repo?.recordTurn(
                    user = text,
                    assistant = instant,
                    source = ConversationTurn.SOURCE_OFFLINE,
                    expectedConversationId = expectedConvId,
                )
                if (turnEpoch.get() != epoch) return@launch
                _state.update { state ->
                    state.copy(
                        messages = state.messages + BubbleChatMessage(BubbleMessageRole.ANSWER, instant),
                        phase = BubbleChatPhase.DONE,
                        canRetry = false,
                    )
                }
                return@launch
            }
            val result = try {
                clientSource.client.startPhoneAgentTurn(
                    text = text,
                    conversationId = expectedConvId,
                    compactedSummary = memCtx?.compactedSummary?.ifBlank { null },
                    memoryContext = memCtx?.agentContextText?.ifBlank { null },
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                PhoneAgentTurnStartResult.Failure(networkError = true)
            }
            currentCoroutineContext().ensureActive()
            if (turnEpoch.get() != epoch) return@launch
            when (result) {
                is PhoneAgentTurnStartResult.Started -> {
                    // T18: the server may auto-approve this turn's messaging
                    // steps; only a turn started here may be accepted here.
                    if (!registerTurn(result.turn.id, epoch)) return@launch
                    follow(result.turn, epoch, expectedConvId)
                }
                is PhoneAgentTurnStartResult.Invalid -> fail(result.message, epoch)
                is PhoneAgentTurnStartResult.Unavailable -> fail(result.message, epoch)
                is PhoneAgentTurnStartResult.Failure -> {
                    if (!result.networkError || !tryOfflineFallback(text, epoch, expectedConvId)) {
                        currentCoroutineContext().ensureActive()
                        fail(result.message, epoch)
                    }
                }
            }
        }
    }

    /**
     * When the PC server is unreachable (offline / no internet), answers the
     * owner's dictated or typed prompt locally via the on-device AI model if
     * enabled and downloaded.
     */
    private suspend fun tryOfflineFallback(
        text: String,
        epoch: Long,
        expectedConversationId: String?,
    ): Boolean {
        val responder = offlineResponder ?: return false
        val ready = try {
            isOfflineAiReady(text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            false
        }
        currentCoroutineContext().ensureActive()
        if (turnEpoch.get() != epoch) return true
        if (!ready) return false

        _state.update { state ->
            state.copy(
                messages = state.messages + BubbleChatMessage(BubbleMessageRole.STEP, MESSAGE_OFFLINE_FALLBACK),
                phase = BubbleChatPhase.RUNNING,
                canRetry = false,
            )
        }
        val answer = try {
            responder(text)?.trim()?.takeIf { it.isNotEmpty() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            null
        }
        currentCoroutineContext().ensureActive()
        if (turnEpoch.get() != epoch) return true
        if (answer == null) return false

        val applied = synchronized(stateLock) {
            if (turnEpoch.get() != epoch) return@synchronized false
            answerRendered = true
            true
        }
        if (!applied) return true
        memoryRepository?.recordTurn(
            user = text,
            assistant = answer,
            source = ConversationTurn.SOURCE_OFFLINE,
            expectedConversationId = expectedConversationId,
        )
        if (turnEpoch.get() != epoch) return true
        _state.update { state ->
            state.copy(
                messages = state.messages + BubbleChatMessage(BubbleMessageRole.ANSWER, answer),
                phase = BubbleChatPhase.DONE,
                canRetry = false,
            )
        }
        return true
    }

    private fun handleMemoryCommand(
        repo: PhoneMemoryRepository,
        command: MemoryCommand,
        epoch: Long,
    ) {
        if (turnEpoch.get() != epoch) return
        if (command is MemoryCommand.NewChat) {
            repo.startNewConversation()
            val applied = synchronized(stateLock) {
                if (turnEpoch.get() != epoch) return@synchronized false
                answerRendered = true
                true
            }
            if (!applied) return
            _state.value = BubbleChatState(
                messages = listOf(
                    BubbleChatMessage(
                        BubbleMessageRole.ANSWER,
                        "Nueva conversación iniciada. Tu memoria persistente sigue activa.",
                    ),
                ),
                phase = BubbleChatPhase.DONE,
            )
            return
        }

        val reply = when (command) {
            is MemoryCommand.Save -> {
                repo.saveMemory(
                    content = command.content,
                    topicKey = command.topicKey,
                    category = command.category,
                    pinned = command.pinned,
                )
                "Guardado en memoria: ${command.content}."
            }
            is MemoryCommand.Recall -> {
                val found = repo.recallMemories(command.query)
                if (found.isEmpty()) {
                    if (command.query.isNullOrBlank()) {
                        "Todavía no tengo recuerdos guardados en la memoria del teléfono."
                    } else {
                        "No encontré recuerdos relacionados con «${command.query}»."
                    }
                } else {
                    buildString {
                        appendLine("Esto es lo que tengo guardado en memoria:")
                        found.forEach { entry -> appendLine("• ${entry.content}") }
                    }.trim()
                }
            }
            is MemoryCommand.Forget -> {
                val removed = repo.forgetMemories(command.query)
                if (removed > 0) {
                    "Eliminé $removed recuerdo(s) de la memoria."
                } else {
                    "No encontré recuerdos relacionados con «${command.query}»."
                }
            }
            MemoryCommand.ForgetAll -> {
                val removed = repo.clearAllMemories()
                if (removed > 0) {
                    "Memoria persistente borrada ($removed recuerdo(s))."
                } else {
                    "La memoria persistente ya estaba vacía."
                }
            }
            MemoryCommand.CompactNow -> {
                repo.compactConversationNow()
                "Conversación compactada. Conservo el resumen y los turnos más recientes."
            }
            MemoryCommand.NewChat -> ""
        }
        val applied = synchronized(stateLock) {
            if (turnEpoch.get() != epoch) return@synchronized false
            answerRendered = true
            true
        }
        if (!applied) return
        _state.update { state ->
            state.copy(
                messages = state.messages + BubbleChatMessage(BubbleMessageRole.ANSWER, reply),
                phase = BubbleChatPhase.DONE,
                canRetry = false,
            )
        }
    }

    private suspend fun follow(
        turn: PhoneAgentTurn,
        epoch: Long,
        expectedConversationId: String?,
    ) {
        var current = turn
        try {
            apply(turn, epoch, expectedConversationId)
            var failures = 0
            while (PhoneAgentTurnStatus.isActive(current.status)) {
                currentCoroutineContext().ensureActive()
                if (turnEpoch.get() != epoch) return
                val next = try {
                    clientSource.client.getPhoneAgentTurn(current.id, pollWaitSeconds)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failures += 1
                    if (failures >= MAX_POLL_FAILURES) {
                        fail(MESSAGE_POLL_FAILED, epoch)
                        return
                    }
                    delay(retryDelayMillis)
                    continue
                }
                currentCoroutineContext().ensureActive()
                if (turnEpoch.get() != epoch) return
                failures = 0
                apply(next, epoch, expectedConversationId)
                current = next
            }
        } finally {
            if (turnEpoch.get() != epoch || !PhoneAgentTurnStatus.isActive(current.status)) {
                unregisterTurn(turn.id)
            }
        }
    }

    /**
     * Folds one server snapshot into the message list. Steps are appended by
     * count (the server only ever appends), the answer once, and a failure or
     * cancellation once. The `answer` step is skipped: the answer itself
     * follows it and saying "Respuesta lista" right before it is noise.
     */
    private fun apply(
        turn: PhoneAgentTurn,
        epoch: Long,
        expectedConversationId: String?,
    ) {
        val newSteps: List<com.idupi.app.domain.model.PhoneAgentTurnStep>
        val terminalMessage: String?
        val answer: String?
        val ownerText: String
        synchronized(stateLock) {
            if (turnEpoch.get() != epoch) return
            lastTurn = turn
            if (PhoneAgentTurnStatus.isTerminal(turn.status)) unregisterTurn(turn.id)
            if (turn.id != activeTurnId) {
                activeTurnId = turn.id
                renderedSteps = 0
                answerRendered = false
                errorRendered = false
            }
            newSteps = turn.steps.drop(renderedSteps)
                .filterNot { it.kind == STEP_KIND_ANSWER }
            renderedSteps = turn.steps.size

            terminalMessage = when {
                errorRendered -> null
                turn.status == PhoneAgentTurnStatus.FAILED -> MESSAGE_FAILED
                turn.status == PhoneAgentTurnStatus.CANCELLED -> MESSAGE_CANCELLED
                !PhoneAgentTurnStatus.isActive(turn.status) && turn.status != PhoneAgentTurnStatus.DONE ->
                    MESSAGE_FAILED
                else -> null
            }
            if (terminalMessage != null) errorRendered = true

            val rawAnswer = turn.answer.trim().takeIf {
                it.isNotEmpty() && turn.status == PhoneAgentTurnStatus.DONE && !answerRendered
            }
            if (rawAnswer != null) {
                answerRendered = true
            }
            ownerText = turn.text.trim().ifBlank { _state.value.lastRequest }
            answer = if (rawAnswer != null && expectedConversationId != null) {
                PhoneMemoryPolicy.extractModelMemoriesAndCleanReply(rawAnswer).cleanReply.ifBlank { rawAnswer }
            } else {
                rawAnswer
            }
        }
        if (answer != null && turnEpoch.get() == epoch) {
            if (expectedConversationId != null) {
                val extracted = PhoneMemoryPolicy.extractModelMemoriesAndCleanReply(turn.answer)
                if (extracted.memories.isNotEmpty()) {
                    memoryRepository?.saveMemories(extracted.memories)
                }
            }
            if (ownerText.isNotBlank()) {
                memoryRepository?.recordTurn(
                    user = ownerText,
                    assistant = answer,
                    source = ConversationTurn.SOURCE_PC,
                    expectedConversationId = expectedConversationId,
                )
            }
        }
        if (turnEpoch.get() != epoch) return

        val phase = when {
            PhoneAgentTurnStatus.isActive(turn.status) -> BubbleChatPhase.RUNNING
            turn.status == PhoneAgentTurnStatus.DONE -> BubbleChatPhase.DONE
            else -> BubbleChatPhase.FAILED
        }

        _state.update { state ->
            val messages = buildList {
                addAll(state.messages)
                newSteps.forEach { add(BubbleChatMessage(BubbleMessageRole.STEP, it.summary)) }
                terminalMessage?.let { add(BubbleChatMessage(BubbleMessageRole.ERROR, it)) }
                answer?.let { add(BubbleChatMessage(BubbleMessageRole.ANSWER, it)) }
            }
            state.copy(
                messages = messages,
                phase = phase,
                canRetry = phase == BubbleChatPhase.FAILED,
            )
        }
    }

    /**
     * Shows a finished turn that started outside this controller (an alert
     * interaction) with the same rendering as a bubble turn: the owner request,
     * the server steps and the final answer. The caller expands the panel.
     */
    fun showExternalTurn(turn: PhoneAgentTurn, request: String?) {
        val epoch = synchronized(stateLock) {
            val nextEpoch = turnEpoch.incrementAndGet()
            turnJob?.cancel()
            turnJob = null
            unregisterTurn()
            activeTurnId = null
            renderedSteps = 0
            answerRendered = false
            errorRendered = false
            lastTurn = turn
            nextEpoch
        }
        val owner = request?.trim().orEmpty()
        _state.update { state ->
            state.copy(
                messages = buildList {
                    addAll(state.messages)
                    if (owner.isNotEmpty()) add(BubbleChatMessage(BubbleMessageRole.OWNER, owner))
                },
                phase = BubbleChatPhase.SENDING,
                canRetry = false,
                lastRequest = owner,
            )
        }
        apply(turn, epoch, expectedConversationId = null)
    }

    /**
     * Shows a finished alert interaction when its turn cannot be loaded: the
     * interaction already carries the final answer (or the short failure).
     */
    fun showExternalResult(request: String?, answer: String, failure: String?) {
        synchronized(stateLock) {
            turnEpoch.incrementAndGet()
            turnJob?.cancel()
            turnJob = null
            unregisterTurn()
            activeTurnId = null
            renderedSteps = 0
            answerRendered = false
            errorRendered = false
        }
        val owner = request?.trim().orEmpty()
        val result = answer.trim()
        val error = failure?.trim().orEmpty()
        _state.update { state ->
            state.copy(
                messages = buildList {
                    addAll(state.messages)
                    if (owner.isNotEmpty()) add(BubbleChatMessage(BubbleMessageRole.OWNER, owner))
                    if (result.isNotEmpty()) {
                        add(BubbleChatMessage(BubbleMessageRole.ANSWER, result))
                    } else {
                        add(BubbleChatMessage(BubbleMessageRole.ERROR, error.ifEmpty { MESSAGE_FAILED }))
                    }
                },
                phase = if (result.isNotEmpty()) BubbleChatPhase.DONE else BubbleChatPhase.FAILED,
                canRetry = false,
                lastRequest = owner,
            )
        }
    }

    // --- guided project flow (G2) ------------------------------------------

    /** One-tap project choice from the pick list. */
    fun chooseProject(index: Int) {
        val flow = projectFlow ?: return
        if (flow.busy) return
        val epoch = turnEpoch.get()
        projectJob?.cancel()
        projectJob = scope.launch {
            val preferences = readProjectPreferences()
            val current = projectFlow ?: return@launch
            applyProjectDecision(
                ProjectOpenFlow.chooseProject(current, index, current.agents, preferences),
                epoch,
            )
        }
    }

    /** One-tap agent choice from the pick list. */
    fun chooseAgent(index: Int) {
        val flow = projectFlow ?: return
        if (flow.busy) return
        applyProjectDecision(ProjectOpenFlow.chooseAgent(flow, index), turnEpoch.get())
    }

    /** One-tap target: 0 = Teléfono, 1 = PC, 2 = Ambos. */
    fun chooseTarget(index: Int) {
        val flow = projectFlow ?: return
        if (flow.busy) return
        val target = when (index) {
            0 -> ProjectTarget.PHONE
            1 -> ProjectTarget.PC
            2 -> ProjectTarget.BOTH
            else -> return
        }
        applyProjectDecision(ProjectOpenFlow.chooseTarget(flow, target), turnEpoch.get())
    }

    /** Cancels the pick list without sending anything to the agent. */
    fun cancelProjectFlow() {
        projectJob?.cancel()
        projectJob = null
        clearProjectFlow()
    }

    /** "Volver a detectar": probes the PC's agents again and rebuilds the step. */
    fun redetectProjectAgents() {
        val flow = projectFlow ?: return
        if (flow.step != ProjectOpenStep.AGENT) return
        projectJob?.cancel()
        projectJob = scope.launch {
            val agents = try {
                clientSource.client.getAgents(redetect = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            val preferences = readProjectPreferences()
            val current = projectFlow ?: return@launch
            applyProjectDecision(
                ProjectOpenFlow.onAgentsLoaded(current, agents, preferences),
                turnEpoch.get(),
            )
        }
    }

    private suspend fun readProjectPreferences(): TerminalAgentPreferences {
        val stored = try {
            projectAgentPreferences()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            TerminalAgentPreferences()
        }
        val shared = try {
            serverTerminalAgentId()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        // The shared terminal agent replaces the phone's global default, but
        // ProjectOpenFlow still checks the per-project override first.
        return if (!shared.isNullOrBlank()) stored.copy(defaultAgentId = shared) else stored
    }

    /**
     * Reads the projects and agents, then opens the guided flow. Project names
     * stay in the UI only; nothing here is logged.
     */
    /** Project names last fetched, used to gate generic phrasings (G2). */
    @Volatile
    private var knownProjects: List<com.idupi.app.domain.model.Project> = emptyList()

    /** Cached project list, fetched once when empty; empty on failure. */
    private suspend fun projectsForGate(): List<com.idupi.app.domain.model.Project> {
        if (knownProjects.isNotEmpty()) return knownProjects
        return try {
            clientSource.client.getProjects().also { knownProjects = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Unknown list: a generic phrasing goes to the agent.
            emptyList()
        }
    }

    private suspend fun handleProjectIntent(intent: ProjectIntent.Open, epoch: Long) {
        val projects = try {
            clientSource.client.getProjects().also { knownProjects = it }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            showProjectFailure(MESSAGE_PROJECTS_UNREACHABLE, epoch)
            return
        }
        if (turnEpoch.get() != epoch) return
        if (projects.isEmpty()) {
            showProjectFailure(MESSAGE_NO_PROJECTS, epoch)
            return
        }
        val agents = try {
            clientSource.client.getAgents(redetect = false)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
        val preferences = readProjectPreferences()
        if (turnEpoch.get() != epoch) return
        applyProjectDecision(
            ProjectOpenFlow.start(
                projects = projects,
                agents = agents,
                preferences = preferences,
                query = intent.query,
                agentQuery = intent.agent,
                target = intent.target,
                lastTarget = projectTargetMemory(),
            ),
            epoch,
        )
    }

    private fun applyProjectDecision(decision: ProjectOpenDecision, epoch: Long) {
        if (turnEpoch.get() != epoch) return
        val next = decision.state
        synchronized(stateLock) { projectFlow = next }
        _state.update { state ->
            state.copy(
                projectPrompt = next?.toPrompt(),
                phase = if (next == null) state.phase else BubbleChatPhase.IDLE,
                canRetry = false,
            )
        }
        for (action in decision.actions) {
            when (action) {
                is ProjectOpenAction.DetectAgents -> redetectProjectAgents()
                is ProjectOpenAction.CreateTerminal -> executeProject(action, epoch)
            }
        }
    }

    private fun executeProject(action: ProjectOpenAction.CreateTerminal, epoch: Long) {
        projectJob?.cancel()
        projectJob = scope.launch {
            val created = try {
                clientSource.client.createPty(
                    cols = PROJECT_TERMINAL_COLS,
                    rows = PROJECT_TERMINAL_ROWS,
                    cwd = action.project.path,
                    agentId = action.agentId,
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                showProjectFailure(MESSAGE_PC_UNREACHABLE, epoch)
                return@launch
            }
            if (turnEpoch.get() != epoch) return@launch
            if (created.id.isBlank()) {
                showProjectFailure(MESSAGE_AGENT_UNAVAILABLE, epoch)
                return@launch
            }
            val opensPhone = action.target == ProjectTarget.PHONE || action.target == ProjectTarget.BOTH
            val opensPc = action.target == ProjectTarget.PC || action.target == ProjectTarget.BOTH
            if (opensPhone) {
                try {
                    openPhoneTerminal(created.id)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // The terminal exists; only opening the phone screen failed.
                }
            }
            if (opensPc) {
                val opened = try {
                    clientSource.client.openPtyOnPc(created.id)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!opened) {
                    showProjectFailure(MESSAGE_PC_WINDOW_FAILED, epoch)
                    return@launch
                }
            }
            rememberProjectTarget(action.target)
            showProjectDone(action.project.name, action.agentId, action.target, epoch)
        }
    }

    private fun showProjectDone(
        projectName: String,
        agentId: String,
        target: ProjectTarget,
        epoch: Long,
    ) {
        if (turnEpoch.get() != epoch) return
        val agentLabel = projectFlow?.agents?.firstOrNull { it.id == agentId }?.label ?: agentId
        val where = when (target) {
            ProjectTarget.PHONE -> "en el teléfono"
            ProjectTarget.PC -> "en el PC"
            ProjectTarget.BOTH -> "en el PC y el teléfono"
        }
        val text = "«$projectName» con $agentLabel abierto $where."
        synchronized(stateLock) { projectFlow = null }
        _state.update {
            it.copy(
                messages = it.messages + BubbleChatMessage(BubbleMessageRole.ANSWER, text),
                projectPrompt = null,
                phase = BubbleChatPhase.DONE,
                canRetry = false,
            )
        }
    }

    /**
     * Shows a neutral failure and keeps the pick list usable: the agent step
     * offers "Volver a detectar" (an uninstalled agent or an unreachable PC).
     */
    private fun showProjectFailure(message: String, epoch: Long) {
        if (turnEpoch.get() != epoch) return
        val next = projectFlow?.copy(
            step = ProjectOpenStep.AGENT,
            busy = false,
            allowRedetect = true,
            hint = message,
        )
        synchronized(stateLock) { projectFlow = next }
        _state.update {
            it.copy(
                messages = it.messages + BubbleChatMessage(BubbleMessageRole.ERROR, message),
                projectPrompt = next?.toPrompt(),
                phase = BubbleChatPhase.IDLE,
                canRetry = false,
            )
        }
    }

    private fun clearProjectFlow() {
        synchronized(stateLock) { projectFlow = null }
        _state.update { it.copy(projectPrompt = null) }
    }

    private fun ProjectOpenState.toPrompt(): BubbleProjectPrompt {
        val options = when (step) {
            ProjectOpenStep.PROJECT -> projects.map { it.name }
            ProjectOpenStep.AGENT -> agents.map { it.label }
            ProjectOpenStep.TARGET -> listOf("Teléfono", "PC", "Ambos")
        }
        return BubbleProjectPrompt(
            step = step,
            title = title,
            hint = hint,
            options = options,
            busy = busy,
            allowRedetect = allowRedetect,
        )
    }

    private fun fail(message: String, epoch: Long) {
        val applied = synchronized(stateLock) {
            if (turnEpoch.get() != epoch) return@synchronized false
            errorRendered = true
            true
        }
        if (!applied) return
        _state.update {
            it.copy(
                messages = it.messages + BubbleChatMessage(BubbleMessageRole.ERROR, message),
                phase = BubbleChatPhase.FAILED,
                canRetry = true,
            )
        }
    }

    private fun registerTurn(turnId: String, epoch: Long): Boolean = synchronized(stateLock) {
        if (turnEpoch.get() != epoch) return@synchronized false
        registeredTurnId = turnId
        OwnerTurnRegistry.register(turnId)
        true
    }

    private fun unregisterTurn(turnId: String? = registeredTurnId) {
        synchronized(stateLock) {
            val id = turnId ?: registeredTurnId ?: return
            OwnerTurnRegistry.remove(id)
            if (registeredTurnId == id) registeredTurnId = null
        }
    }

    companion object {
        private fun loadInitialState(repo: PhoneMemoryRepository?): BubbleChatState {
            val turns = repo?.snapshot()?.conversation?.turns.orEmpty()
            if (turns.isEmpty()) return BubbleChatState()
            val restored = buildList {
                for (turn in turns) {
                    if (turn.user.isNotBlank()) add(BubbleChatMessage(BubbleMessageRole.OWNER, turn.user))
                    if (turn.assistant.isNotBlank()) add(BubbleChatMessage(BubbleMessageRole.ANSWER, turn.assistant))
                }
            }
            return BubbleChatState(
                messages = restored,
                phase = BubbleChatPhase.IDLE,
                lastRequest = turns.lastOrNull()?.user.orEmpty(),
            )
        }

        const val MESSAGE_THINKING = "Pensando…"
        const val MESSAGE_OFFLINE_FALLBACK = "Sin conexión con la PC · Respondiendo en el teléfono…"
        const val MESSAGE_FAILED = "El agente no pudo completar el pedido."
        const val MESSAGE_CANCELLED = "El pedido se canceló."
        const val MESSAGE_POLL_FAILED =
            "No se pudo seguir el pedido. Revisa la conexión con la PC."

        // G2 — project flow. Neutral Spanish, no project/agent data in logs.
        const val MESSAGE_PROJECTS_UNREACHABLE =
            "No pude leer tus proyectos: la PC no responde."
        const val MESSAGE_NO_PROJECTS =
            "No hay proyectos en la PC. Agrega uno desde Proyectos."
        const val MESSAGE_PC_UNREACHABLE =
            "No pude abrir el proyecto: la PC no responde."
        const val MESSAGE_AGENT_UNAVAILABLE =
            "No pude abrir el proyecto con ese agente. Puede que no esté instalado."
        const val MESSAGE_PC_WINDOW_FAILED =
            "El proyecto quedó en el teléfono, pero no pude abrir la ventana en la PC."

        /** PTY size for a project terminal opened from the bubble. */
        private const val PROJECT_TERMINAL_COLS = 100
        private const val PROJECT_TERMINAL_ROWS = 30

        /** The server's final step duplicates the answer; it is not shown. */
        private const val STEP_KIND_ANSWER = "answer"

        const val DEFAULT_POLL_WAIT_SECONDS = 25
        const val DEFAULT_RETRY_DELAY_MS = 2_000L

        /** Consecutive long-poll failures tolerated before the turn fails. */
        const val MAX_POLL_FAILURES = 3
    }
}
