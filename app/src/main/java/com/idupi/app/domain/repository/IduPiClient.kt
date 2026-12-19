package com.idupi.app.domain.repository

import com.idupi.app.data.health.HealthSamplesUpload
import com.idupi.app.data.phone.PhoneStatus
import com.idupi.app.domain.model.*
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

@Serializable
data class SessionHistoryItem(
    val id: String,
    val role: String,
    val text: String,
    val timestamp: Long = System.currentTimeMillis()
)

@Serializable
data class AiModelItem(
    val id: String,
    val name: String,
    val provider: String
)

interface IduPiClient {
    suspend fun getStatus(): ServerStatus
    suspend fun getProjects(): List<Project>
    suspend fun addProject(name: String, path: String): String?
    /** Round 2: creates a folder under the projects root (`POST /projects/create`). */
    suspend fun createProject(name: String): Project
    suspend fun selectProject(projectId: String)
    suspend fun getSessions(engine: String = "all", cursor: String? = null, limit: Int = 30, includeAll: Boolean = false): SessionsPage
    suspend fun getSessionCounts(includeAll: Boolean = false): SessionCountsResponse
    /** Starts a fresh CLI session on the active engine, keeping the chosen model. */
    suspend fun startNewSession(): Boolean
    suspend fun getSessionHistory(sessionId: String): List<SessionHistoryItem>
    suspend fun resumeSession(sessionId: String): Boolean
    suspend fun getAvailableModels(): List<AiModelItem>
    suspend fun switchModel(modelName: String, provider: String? = null): Boolean
    suspend fun selectEngine(engineId: String): Boolean
    
    // Multiterminal PC Manager: live interactive PTYs only. The older
    // /api/v1/terminals log-stream list is gone; Procesos shows the real OS
    // process list instead (see getOsProcesses below).

    // Interactive PTY terminals (ConPTY on the PC, xterm.js on the phone).
    // The stream is raw VT bytes over a chunked response: it replays recent
    // output first, then goes live, and ENDS when the shell exits or when the
    // client falls far enough behind that the server drops it -- reconnect is
    // the recovery path for that case, not an error.
    suspend fun createPty(
        cols: Int,
        rows: Int,
        cwd: String? = null,
        agentId: String? = null
    ): PtyInfo
    suspend fun listPtys(): List<PtyInfo>

    /**
     * CLI agents the PC detected on its PATH (G1). [redetect] probes again
     * instead of answering the cached list.
     */
    suspend fun getAgents(redetect: Boolean = false): List<AgentInfo>
    fun ptyStream(id: String): Flow<ByteArray>
    /**
     * Round 2 text follow stream (`GET /api/v1/pty/{id}/text`): ANSI-stripped,
     * CR/LF-normalized lines as [PtyTextEvent.Tail]/[Lines]/[Exit]. Unlike
     * [ptyStream]'s raw bytes, this is plain SSE and ends when the child exits.
     */
    fun ptyTextStream(id: String): Flow<PtyTextEvent>
    suspend fun ptyInput(id: String, data: String)
    suspend fun ptyResize(id: String, cols: Int, rows: Int)
    suspend fun killPty(id: String): Boolean

    /**
     * "Continuar en PC" (G3): asks the server to open a console window on the
     * PC attached to this same live PTY. The phone's stream stays attached, so
     * both stay live. Throws [IduPiHttpException] when the terminal is gone or
     * the window cannot be opened.
     */
    suspend fun openPtyOnPc(id: String)

    // APK deliveries pushed from the PC (`idupi-push <archivo.apk>`).
    suspend fun listDeliveries(): List<DeliveryInfo>

    /**
     * Live PC metrics for the Dashboard: CPU/RAM usage, GPU via nvidia-smi and
     * optional CPU temperature/power from LibreHardwareMonitor. Every sensor
     * may be null; the server never fabricates a reading.
     */
    suspend fun getSystemMetrics(): SystemMetrics

    /**
     * Every process on the PC (`GET /api/v1/os/processes`), with window titles,
     * working-set memory, CPU % and the server's category/protected flags.
     */
    suspend fun getOsProcesses(): OsProcessSample

    /**
     * Asks the PC to end a process. 404 means it was already gone ([KillProcessOutcome.GONE]),
     * 409 means the server protects it ([KillProcessOutcome.PROTECTED]); any other
     * failure throws so the UI can surface the real error.
     */
    suspend fun killOsProcess(pid: Int): KillProcessOutcome

    /**
     * Streams one delivery's APK bytes. Chunked like [ptyStream] so the
     * installer can write straight into a PackageInstaller session instead of
     * buffering the whole APK in memory.
     */
    fun downloadDelivery(id: String): Flow<ByteArray>

    /** `false` when the server reports 404 (already gone). */
    suspend fun deleteDelivery(id: String): Boolean

    fun connectChat(): Flow<ChatEvent>
    suspend fun sendMessage(message: String)

    // Shared app settings (desk-phone parity P3): one server-side source of
    // truth for the theme and the agent. [appSettingsFlow] is the SSE stream;
    // its first frame is the current body and every accepted PUT publishes one
    // more, so the phone follows a change made on the desk.
    suspend fun getAppSettings(): AppSettings
    suspend fun putAppSettings(partial: AppSettingsPartial, baseRevision: Int? = null): AppSettings
    fun appSettingsFlow(): Flow<AppSettings>

    /** Full provider/model catalog, scoped by the server to its active CLI keys. */
    suspend fun getAgentCatalog(): AppAgentCatalogResponse

    /**
     * POST [requestId]'s answer back to the server. The body is the structured
     * JSON `{ value, token, sessionId }` -- NOT a stringified boolean, which is
     * the bug that motivated this change (the previous call sent
     * `value.toString()`, turning `true` into the literal text "true" and
     * getting rejected by the server's exact-type validation).
     *
     * `token` and `sessionId` MUST come from the same `UiRequest` that the SSE
     * `ui_request` frame delivered -- they are how the server binds the answer
     * to the session and rejects stale answers with 409.
     *
     * @param value   Any JSON-serializable answer; select/input take a String,
     *                confirm takes a Boolean. `RealIduPiClient` lifts it into
     *                a `JsonElement` before posting so the wire type matches
     *                the registry's `validateUiAnswer` predicate.
     */
    suspend fun sendUiResponse(requestId: String, value: Any, token: String, sessionId: String)
    suspend fun cancelCurrentTask()
    suspend fun getProjectFiles(projectId: String): List<FileNode>
    suspend fun getFileContent(projectId: String, path: String): String
    suspend fun resetTerminal()
    suspend fun getAvailableCommands(): List<QuickCommand>
    suspend fun browseDirectory(path: String? = null): DirectoryBrowseResponse
    suspend fun removeProjects(projectIds: List<String>, deleteFiles: Boolean = false): Boolean
    suspend fun getAlerts(): List<SupervisorAlert>
    suspend fun markAlertAsRead(alertId: String)
    suspend fun approveMasterPlan(planId: String)
    suspend fun rejectMasterPlan(planId: String, reason: String)
    suspend fun toggleGuardrails(enable: Boolean)
    suspend fun getOrchestratorStatus(): OrchestratorStatus
    suspend fun updateOrchestratorModel(engine: String, phase: String, modelId: String, providerId: String? = null, effort: String? = null): Boolean
    suspend fun runOrchestratorAction(action: String): OrchestratorActionResponse
    suspend fun getProviderModels(providerId: String): List<ProviderModelItem>
    suspend fun applySddProfile(profileId: String): Boolean
    suspend fun saveSddProfile(profile: SddProfileItem): Boolean
    suspend fun deleteSddProfile(profileId: String): Boolean

    // Phone inbox (phone-inbox T2). `POST /inbox/messages` answers 202 with the
    // stored item while the PC analyzes it asynchronously; polling
    // [getInboxItems] is how the UI sees status/importance/summary appear.
    suspend fun postInboxMessage(message: InboxMessageRequest): InboxItem
    suspend fun getInboxItems(limit: Int = 50): List<InboxItem>
    /** Round 2: deletes one notice (`DELETE /api/v1/inbox/{id}`); false on 404. */
    suspend fun deleteInboxItem(id: String): Boolean
    /** Round 2: deletes every notice (`DELETE /api/v1/inbox`); returns removed. */
    suspend fun deleteAllInboxItems(): Int
    suspend fun setInboxItemState(id: String, state: String): InboxItem
    suspend fun retryInboxItem(id: String): InboxItem

    /**
     * notification-flow T10: records one owner line so the PC learns their
     * voice for that conversation. Best effort; the caller may ignore failures.
     */
    suspend fun postInboxStyleSample(
        app: String,
        conversation: String,
        text: String,
        sentAt: String,
        source: String
    )
    suspend fun getInboxConfig(): InboxConfig
    /**
     * [proactive] (alerts-flow A4) is optional: null keeps whatever the PC has,
     * so a caller that only changes the agent never turns the feature off.
     */
    suspend fun updateInboxConfig(
        agent: String,
        model: String,
        effort: String,
        proactive: Boolean? = null,
        groupDigestMinutes: Int? = null
    ): InboxConfig
    /** Empty list for agents whose catalog the server does not cache yet. */
    suspend fun getInboxModels(agent: String): List<String>

    // Conversation digest (inbox-management T4). `requestInboxDigest` asks the
    // PC to summarize the chat's open items (202 while it runs); repeated calls
    // are cached by the server while the included ids and texts do not change.
    suspend fun requestInboxDigest(app: String, conversation: String): InboxDigest
    suspend fun getInboxDigest(app: String, conversation: String): InboxDigest

    /**
     * Promotions digest (alerts-flow A2): one summary over every open
     * promotion in every app, cached by the server until the promotions
     * change. It never suggests a reply.
     */
    suspend fun requestInboxPromotionsDigest(): InboxDigest
    suspend fun getInboxPromotionsDigest(): InboxDigest

    /** Closes every open item of one chat as `handled` or `dismissed`. */
    suspend fun setInboxConversationState(app: String, conversation: String, state: String): Int

    /** Generates an alternative recommended reply for one conversation. */
    suspend fun reformulateInboxReply(
        app: String,
        conversation: String,
        currentReply: String,
        previousReplies: List<String> = emptyList(),
    ): String

    /**
     * Interactuar (alerts-flow A3): hands one owner instruction to the PC agent,
     * which works in [projectId] (or in no project when null) with read-only
     * tools. The server answers 202 with the item's `running` interaction; the
     * answer arrives later on the item and polling picks it up.
     */
    suspend fun interactWithInboxItem(
        id: String,
        instruction: String,
        projectId: String? = null
    ): InboxItem

    /**
     * Closes every open promotion in one call (`handled`); returns how many
     * items left the list.
     */
    suspend fun setInboxPromotionsState(state: String): Int

    // Phone status reporting (phone-agent T2). The server stores the snapshot
    // as the phone's latest state and its history; the body field names are the
    // contract in idupi-server/docs/phone.md ("Status snapshot contract").
    suspend fun postPhoneStatus(status: PhoneStatus)

    // Phone calendar reporting (phone-calendar T2). The phone owns the
    // calendars; this replaces the PC's snapshot of the next 14 days.
    suspend fun postPhoneCalendar(snapshot: PhoneCalendarSnapshot)

    // Phone health (phone-health T2). The phone owns the sensors and Health
    // Connect; the PC keeps the merged daily history. `installApps` travels
    // with every upload so the PC knows which apps have a reading route.
    suspend fun postHealthSamples(upload: HealthSamplesUpload)
    suspend fun getHealthSummary(days: Int = 7): HealthSummary
    suspend fun getHealthSources(): HealthSourcesResponse

    /**
     * Asks the PC to read the apps that do not publish to Health Connect
     * (phone-health T3). `sources` empty means the server's default source set;
     * the answer is a job the UI polls with [getHealthRefresh].
     */
    suspend fun refreshHealth(sources: List<String> = emptyList()): HealthRefreshJob
    suspend fun getHealthRefresh(id: String): HealthRefreshJob

    /**
     * Daily digest (phone-health T3). [getHealthDigest] reads the cached record
     * for an owner-local date (today when null) and never runs the agent;
     * [requestHealthDigest] asks for a generation (or a forced one) and answers
     * immediately with `analyzing` or the cached `ready` record.
     */
    suspend fun getHealthDigest(date: String? = null): HealthDigest
    suspend fun requestHealthDigest(refresh: Boolean = false, date: String? = null): HealthDigest

    /** PC hidden-reading state (ADB, scrcpy, saved targets) for Ajustes > SALUD. */
    suspend fun getHealthAdbStatus(): HealthAdbStatus

    /**
     * Pending PC proposals, newest first (phone-calendar T3). The PC never
     * writes to a calendar: the owner approves or rejects each one here.
     */
    suspend fun getPhoneCalendarProposals(
        status: String = PhoneCalendarProposalStatus.PENDING,
        limit: Int = 50,
    ): PhoneCalendarProposalsResponse

    /**
     * Reports the owner's decision. Throws [com.idupi.app.data.remote.IduPiHttpException]
     * with 409 when the proposal was already decided or expired, and 404 when
     * it no longer exists.
     */
    suspend fun decidePhoneCalendarProposal(
        id: String,
        decision: String,
        eventId: String? = null,
    ): PhoneCalendarProposal

    /** Agenda auto mode switch persisted on the PC (polish-round T4). */
    suspend fun getPhoneCalendarSettings(): PhoneCalendarSettings

    suspend fun setPhoneCalendarSettings(settings: PhoneCalendarSettings): PhoneCalendarSettings

    /**
     * Phone long-poll for the next PC command (phone-agent T3).
     *
     * @return the raw JSON of the `command` object, or null when the server
     *   answers 204. Parsing/validation belongs to `CommandParser`, and the raw
     *   form keeps a rejected command's id available for the failure result.
     */
    suspend fun getNextPhoneCommand(waitSeconds: Int): String?

    /** Posts the execution result for one command; the server marks it done/failed. */
    suspend fun postPhoneCommandResult(
        commandId: String,
        ok: Boolean,
        result: JsonElement? = null,
        error: String? = null
    )

    /**
     * Uploads one pulled image (presentations F1) under the command id that
     * requested it; returns the local path on the PC the agent can read.
     */
    suspend fun uploadPhoneMedia(
        requestId: String,
        name: String,
        bytes: ByteArray
    ): String

    /**
     * Pending phone approvals (phone-approvals T2). The server parks every risky
     * command here until the owner decides on this phone.
     */
    suspend fun getPhoneApprovals(
        state: String = PhoneApprovalState.PENDING,
        limit: Int = 50,
    ): PhoneApprovalsResponse

    /**
     * Reports the owner's decision. A 409 (expired / already decided) and a 404
     * come back as typed values instead of exceptions, so every caller handles
     * "no longer valid" the same way.
     */
    suspend fun decidePhoneApproval(id: String, approve: Boolean): PhoneApprovalDecisionResult

    /**
     * Starts one phone bubble turn (phone-bubble T6). The server answers 202
     * with the queued turn, 400/413 for invalid text and 503 when the
     * configured agent cannot run phone turns; all three are typed values here
     * so the bubble shows copy instead of a stack trace.
     *
     * R10h: [systemInstruction] is a trusted, bounded per-turn contract for
     * the PC agent (the car action contract). It travels with the request and
     * is never stored in the turn record.
     */
    suspend fun startPhoneAgentTurn(
        text: String,
        conversationId: String? = null,
        compactedSummary: String? = null,
        memoryContext: String? = null,
        systemInstruction: String? = null,
    ): PhoneAgentTurnStartResult

    /**
     * Long-polls one turn. The server holds the request until the status, the
     * steps or the answer change, or [waitSeconds] pass (0..30).
     */
    suspend fun getPhoneAgentTurn(id: String, waitSeconds: Int = 25): PhoneAgentTurn

    /**
     * R7f: asks the PC to cancel one phone agent turn
     * (`POST /api/v1/phone/agent/turns/{id}/cancel`).
     *
     * `true` means the PC accepted it or the turn was already over; `false`
     * means the server is too old to know the route (404/405), so the caller
     * logs "unsupported" instead of treating it as a failure. Any other
     * transport or server error is thrown. Default: `false`, so test doubles
     * that predate the route keep compiling and opt in explicitly.
     */
    suspend fun cancelPhoneAgentTurn(id: String): Boolean = false

    /** Recent turns, newest first (1..20); used to reconnect after a restart. */
    suspend fun listPhoneAgentTurns(limit: Int = 20): List<PhoneAgentTurn>

    // Remote screen module (docs/remote-screen-module.md)
    suspend fun getScreenMonitors(): List<ScreenMonitor>

    /**
     * Opens the binary chunked frame stream for one monitor. Frames are raw
     * JPEG with wire framing -- NOT SSE, NOT base64.
     */
    fun screenFrames(request: ScreenStreamRequest): Flow<ScreenWireMessage>

    /**
     * Opens the PC audio loopback stream: first chunk(s) carry one JSON
     * header line (format/sampleRate/channels), then raw s16le PCM flows.
     * The ViewModel owns the AudioTrack; this is only the pipe.
     */
    fun screenAudio(): Flow<ByteArray>

    /** Must be called AFTER a frame is rendered; the server paces on it. */
    suspend fun acknowledgeScreenFrame(sid: String, frameId: Int, bytes: Int, renderMs: Long)

    /**
     * Changes stream quality LIVE: "auto" hands the server ladder the wheel,
     * a preset name ("baja"|"media"|"alta"|"ultra") pins it. No restart.
     */
    suspend fun changeScreenQuality(sid: String, quality: String)

    /** What the server allows: remote input ships OFF behind an explicit opt-in. */
    suspend fun getScreenConfig(): ScreenRemoteConfig

    /** Sends one mouse event with NORMALISED coordinates (hito 6). */
    suspend fun sendScreenInput(event: ScreenInputEvent)

    // Updates inbox (updates-inbox T5, S7/S9). idu-pi owns detection, notes,
    // previews and installers on the PC; the phone only reads the server's
    // cached feed and starts server-side jobs. Item ids contain ':' '/' '@',
    // so RealIduPiClient percent-encodes each one as a SINGLE path segment.
    suspend fun getUpdates(): UpdatesFeed
    suspend fun refreshUpdates(): UpdatesFeed
    suspend fun getUpdateNotes(id: String): UpdateNotes
    suspend fun requestUpdateSummary(id: String): UpdateSummary
    suspend fun getUpdateSummary(id: String): UpdateSummary

    /** Starts the async apply job and returns its `jobId` (202). */
    suspend fun applyUpdates(ids: List<String>): String
    suspend fun getUpdateJob(jobId: String): UpdateJob

    /** Confirms `review`/`unchecked` items; answers the updated job. */
    suspend fun confirmUpdateJob(jobId: String, ids: List<String>): UpdateJob

    /** Auto-update applies only items whose preview verdict is `compatible`. */
    suspend fun getUpdatesSettings(): UpdatesSettings
    suspend fun setUpdatesSettings(autoUpdate: Boolean): UpdatesSettings
}
