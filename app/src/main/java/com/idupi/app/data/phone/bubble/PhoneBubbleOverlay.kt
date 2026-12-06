package com.idupi.app.data.phone.bubble

import android.accessibilityservice.AccessibilityService
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.CalendarContract
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.AccessibilityWindowInfo
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.compose.ui.graphics.toArgb
import com.idupi.app.MainActivity
import com.idupi.app.R
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.inbox.AlertOpener
import com.idupi.app.data.inbox.InboxAlertHost
import com.idupi.app.data.inbox.InboxAlertPolicy
import com.idupi.app.data.inbox.InboxAlertRow
import com.idupi.app.data.inbox.InboxAlertRowKind
import com.idupi.app.data.inbox.InboxCaptureController
import com.idupi.app.data.inbox.InboxConversationClosures
import com.idupi.app.data.inbox.InboxConversationNormalizer
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.inbox.InboxNotifier
import com.idupi.app.data.inbox.ReadySuggestionPolicy
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.inbox.ai.OfflinePhoneActionPolicy
import com.idupi.app.data.inbox.ai.OnDeviceAiAvailability
import com.idupi.app.data.inbox.ai.OnDeviceAiProvider
import com.idupi.app.data.inbox.ai.OnDeviceSummaryPolicy
import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.inbox.isLocalNotice
import com.idupi.app.data.inbox.noticeIdentity
import com.idupi.app.data.inbox.quiet.QuietChannelManager
import com.idupi.app.data.phone.approval.AlertAnswerHost
import com.idupi.app.data.phone.approval.AppLabels
import com.idupi.app.data.phone.approval.ApprovalNotifier
import com.idupi.app.data.phone.approval.ApprovalVoiceFallback
import com.idupi.app.data.phone.approval.ApprovalVoiceHost
import com.idupi.app.data.phone.approval.ApprovalVoiceKind
import com.idupi.app.data.phone.approval.ApprovalVoiceRoute
import com.idupi.app.data.phone.approval.ApprovalVoiceRouting
import com.idupi.app.data.phone.approval.OwnerTurnRegistry
import com.idupi.app.data.phone.approval.PendingApprovalsStore
import com.idupi.app.data.phone.approval.PhoneApprovals
import com.idupi.app.data.phone.approval.ShellPlanText
import com.idupi.app.data.phone.control.AccessibilityControlState
import com.idupi.app.data.phone.control.PhoneCommand
import com.idupi.app.data.phone.control.PhoneCommandExecutor
import com.idupi.app.data.phone.control.SystemAction
import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.data.phone.memory.PhoneMemoryPolicy
import com.idupi.app.data.phone.memory.PhoneMemoryProvider
import com.idupi.app.data.phone.offline.OfflineAssistantIntent
import com.idupi.app.data.phone.offline.OfflineAssistantPolicy
import com.idupi.app.data.phone.offline.OfflineVoiceRecorder
import com.idupi.app.data.phone.project.ProjectOpenStep
import com.idupi.app.data.phone.project.ProjectTarget
import com.idupi.app.data.settings.AppSettingsProvider
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.settings.SettingsRepository
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxInteraction
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.PhoneAgentTurnStatus
import com.idupi.app.domain.model.PhoneApproval
import com.idupi.app.domain.model.ThemeSettings
import com.idupi.app.ui.navigation.AppNavigationIntents
import com.idupi.app.ui.theme.ThemePalettes
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The floating IDUPI bubble (phone-bubble T4, glass pass T9, docking T10),
 * drawn by the accessibility service with `TYPE_ACCESSIBILITY_OVERLAY` (no
 * extra permission).
 *
 * Classic Views, not Compose: the overlay lives in a Service, outside any
 * Activity, so Compose would need a hand-built lifecycle owner, saved-state
 * registry and recomposer around a window that is added and removed at
 * runtime. The panel is a handful of widgets; plain Views keep the IME focus
 * behaviour and the window lifecycle obvious.
 *
 * The look follows the owner's theme (T9): `ThemePalettes.resolve` turns the
 * persisted `ThemeSettings` into `AppColors`, `toArgb()` flattens each Compose
 * `Color`, and [BubbleGlassStyle] derives the translucent glass surfaces. No
 * colour constants live here except the semantic error/warning pair.
 *
 * Collapsed it is a draggable glass circle with the translucent hedgehog mark
 * that breathes slowly; releasing snaps it to the nearest vertical edge (the
 * same `snapBubbleToEdge` rule as the fullscreen bubble) and, after a short
 * idle, slides it half off that edge (T10). Tapping expands a focusable glass
 * panel so the keyboard can reach the text field; minimizing collapses it and
 * cancels the long poll ([BubbleChatController.close]).
 *
 * Voice (T5) plugs into this shell, and since T11 the panel owns the
 * microphone: `SpeechRecognizer` runs inside the overlay, partial hypotheses
 * stream into the field, level bars follow `onRmsChanged` and the system sheet
 * remains only as the fallback when the phone cannot dictate in-process. Since
 * T22 a failing on-device recognizer is replaced by the standard one for the
 * rest of the overlay's life, and a standard recognizer that cannot serve the
 * request hands the mic to that sheet instead of leaving a dead-end error.
 * Since T21 a dictated final transcript is read back on screen and out loud and
 * may be sent after the owner's spoken confirmation ("como Android Auto con
 * Gemini"); T23 removed that request read-back: a dictated request now goes
 * straight to the agent, and the spoken loop serves the approval of an outbound
 * message instead. While a bubble turn started on this phone is active, a
 * messaging approval raised by the phone's own risk gate is asked out loud in
 * the panel and approved, rejected, read back or extended by voice. The
 * approval banner (T7) is rendered by the same shell; it never decides.
 */
class PhoneBubbleOverlay(
    private val service: AccessibilityService,
    private val commandExecutor: PhoneCommandExecutor? = null,
    private val controller: BubbleChatController = defaultBubbleController(service, commandExecutor),
    private val approvals: PendingApprovalsStore = PhoneApprovals.pendingStore,
    private val settings: SettingsRepository = SettingsProvider.repository,
    /** Service-owned override for a suggestion-only bubble (T5). */
    private val requestTemporarySession: (() -> Boolean)? = null,
    private val endTemporarySession: (() -> Unit)? = null,
) {

    private val windowManager =
        service.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val liquidMotion = BubbleLiquidMotion(service, windowManager)
    private val liquidPhysics = BubbleLiquidPhysics()
    private val keyguardManager =
        service.getSystemService(Context.KEYGUARD_SERVICE) as? android.app.KeyguardManager
    private val density = service.resources.displayMetrics.density
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Posts the usual approval notification when the voice loop cannot. */
    private val approvalNotifier by lazy { ApprovalNotifier(service) }

    /** Reads and edits the app behind for the voice approval (T23). */
    private val screenReader by lazy { ApprovalScreenReader(service) }

    private var root: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var stateJob: Job? = null
    private var voiceJob: Job? = null
    private var permissionJob: Job? = null
    private var themeJob: Job? = null
    private var agentSettingsJob: Job? = null
    private var dockJob: Job? = null
    private var recordingJob: Job? = null

    private var mode = BubbleMode.COLLAPSED

    /** Read from the approval poll thread when it offers an approval. */
    @Volatile
    private var visible = false

    /**
     * Ends a session-only show requested by the system assistant
     * (assistant-key T1); null when the panel was not opened by that path.
     */
    private var assistantSessionEnded: (() -> Unit)? = null

    /** Current window top-left while fully visible, in pixels. */
    private var position = 0 to 0

    /** Last circle position, restored when the panel collapses. */
    private var collapsedPosition = 0 to 0

    /**
     * Last expanded-panel spot, remembered while the service lives (T15). Null
     * until the first expansion, which centers the panel horizontally.
     */
    private var panelPosition: Pair<Int, Int>? = null

    /** Keyboard and window-focus state of the expanded panel (T16). */
    private var focusState = BubbleFocusState()

    /** Whether the window is currently tucked half off its edge (T10). */
    private var docked = false

    /** Milliseconds (uptime) of the last touch on the circle. */
    private var lastTouchAt = 0L

    /** A finger is moving the window right now. */
    private var dragging = false

    private var chatState = BubbleChatState()
    private var approvalUi = BubbleApprovalUi(
        waitingForApproval = false,
        badgeVisible = false,
        pendingCount = 0,
    )

    /** Glass colours for the owner's current theme; rebuilt on theme changes. */
    private var style: BubbleGlassStyle = glassStyleOf(ThemeSettings())

    private var pill: View? = null
    private var pillLiquid: BubbleLiquidFill? = null
    private var mark: ImageView? = null
    private var badge: TextView? = null
    private var lastBubbleCueCount = 0

    /** Small red dot of an armed suggested reply (alert actions T5). */
    private var suggestionDot: TextView? = null

    /** Pure state machine of the T5 suggestion; [SuggestionBubblePolicy]. */
    private var suggestionState = SuggestionBubbleState.IDLE
    private var suggestionText = ""

    /** The F1 suggestion currently showing as a row of the Navi card. */
    private var f1Suggestion: SuggestionOffer? = null
    private var reformulatingSuggestion = false
    private var reformulateJob: Job? = null
    private val previousSuggestionReplies = mutableListOf<String>()

    /** Alert ids whose chip cue was already presented to the owner. */
    private val shownAlertIds = mutableSetOf<String>()
    private var suggestionJob: Job? = null
    private var wiggleAnimator: ValueAnimator? = null
    private var chipView: View? = null
    private var cardRoot: View? = null
    private var noticesRows: LinearLayout? = null
    private var noticesOpenedFromChat = false

    /** Pending-offer retry loop and the 60 s expiry watchdog (T5 follow-up). */
    private var pendingRetryJob: Job? = null
    private var pendingExpiryJob: Job? = null
    private var temporarySessionJob: Job? = null
    private var temporarySuggestionSession = false

    /**
     * Last settings values for the pure delivery gate. Both start optimistic:
     * the first settings emission corrects them, and a pending offer must not
     * be dropped before its own settings are known.
     */
    private var bubbleEnabled = true
    private var bubbleSettingsLoaded = false
    private var phoneControlEnabled = true

    /** Last wait sentence, so the 500 ms loop does not spam the log. */
    private var lastPendingWait: String? = null
    private var panel: LinearLayout? = null
    private var messagesContainer: LinearLayout? = null
    private var messagesScroll: ScrollView? = null
    /** Pick list of the G2 project flow, above the input. */
    private var projectPromptRow: LinearLayout? = null
    private var agentIndicator: TextView? = null
    private var statusLine: TextView? = null
    private var approvalBanner: View? = null
    private var recordingBanner: View? = null
    private var retryButton: Button? = null
    private var input: EditText? = null
    private var sendButton: Button? = null
    private var voiceButton: Button? = null
    private var voiceHint: TextView? = null
    private var voiceListeningRow: View? = null
    private var voiceLevels: VoiceLevelView? = null

    /** Read-back line of the spoken loop: the approval question (T21/T23). */
    private var confirmPrompt: TextView? = null

    /**
     * Aprobar / Rechazar under the read-back line (phone-dashboard T4). Shown
     * only while a bubble approval owns the loop.
     */
    private var confirmButtons: View? = null

    /** Text currently on the read-back line; null hides it. */
    private var confirmPromptText: String? = null

    /** In-bubble dictation state (T11); the reducer is the only writer. */
    private var voiceState: BubbleVoiceState = BubbleVoiceState.Idle

    /** Voice confirmation loop state (T21, approval loop since T23). */
    private var confirmState: BubbleConfirmState = BubbleConfirmState.Idle

    /**
     * The one approval the voice loop owns (T23). Only this id can be approved
     * or rejected by voice; cleared as soon as the loop leaves it.
     */
    private var voiceApproval: PhoneApproval? = null

    /** Which sentence the loop speaks: message (T23), cache or uninstall (T4). */
    private var voiceApprovalKind: ApprovalVoiceKind = ApprovalVoiceKind.MESSAGE

    private val appLabels by lazy { AppLabels.resolver(service) }

    /**
     * The routed approval was seen in a pending poll. From then on, a poll
     * without it means another surface decided it or it expired.
     */
    private var voiceApprovalSeenPending = false

    /** Spoken read-back engine; created on first use, shut down in [destroy]. */
    private var tts: TextToSpeech? = null

    /** The engine finished initializing and has a usable Spanish voice. */
    private var ttsReady = false

    /** Initialization or voice selection failed; the loop skips the speech. */
    private var ttsFailed = false

    /** Prompt or assistant answer waiting for the engine to initialize. */
    private var pendingSpeech: String? = null

    /** Which bubble flow currently owns the shared TTS engine. */
    private var ttsMode = BubbleTtsMode.IDLE

    /** Index of the assistant answer currently being spoken aloud, if any. */
    private var speakingMessageIndex: Int? = null

    /** Open the follow-up microphone once the dictated question finishes speaking. */
    private var pendingFollowUpAfterTts = false

    /** Monotonic utterance id so stale TTS callbacks never clobber newer speech. */
    private var ttsUtteranceSeq = 0L
    private var activeUtteranceId: String? = null

    /** Transient ducking audio focus held while IDUPI speaks aloud. */
    private var ttsAudioFocusRequest: AudioFocusRequest? = null

    /** Live speaker buttons indexed by message position for zero-flicker toggle updates. */
    private val speakingMessageButtons = mutableMapOf<Int, ImageView>()

    /** Live in-process recognizer; created on first use, destroyed on collapse. */
    private var speech: SpeechRecognizer? = null

    /** Whether [speech] is the on-device model; drives the T22 recovery table. */
    private var speechOnDevice = false

    /** Installed on-device SODA language packs discovered via API 33+ checkRecognitionSupport. */
    @Volatile
    private var installedOnDeviceLanguages: List<String> = emptyList()

    @Volatile
    private var onDeviceSupportChecked = false

    /**
     * The on-device model failed once (T22). It is never created again for the
     * life of this overlay: on-device models usually lack the owner's Spanish
     * locale, and the standard recognizer is the one the phone accepts.
     */
    private var onDeviceRecognizerDisabled = false

    /** Recognition request of the live attempt; the T22 retry resends it. */
    private var speechIntent: Intent? = null

    /** The owner tapped Detener; a late error must not restart the microphone. */
    private var stopRequested = false

    /** Where the last request came from; the follow-up only applies to voice (T17). */
    private var requestOrigin = BubbleRequestOrigin.TYPED

    /** The field holds a transcript the owner has not edited since (T17). */
    private var dictatedDraft = false

    /** True while the overlay writes the field itself; the watcher ignores it. */
    private var applyingTranscript = false

    private var idleAnimator: ValueAnimator? = null
    private var dockAnimator: ValueAnimator? = null

    /**
     * True when this panel was opened for a Dashboard request while the
     * visibility gate had it hidden (phone-dashboard T2). Minimizing then
     * removes the window again instead of leaving a bubble the owner's setting
     * keeps off.
     */
    private var ownerRequestSessionOnly = false

    init {
        // The Dashboard's "Optimizar teléfono" sends through the bubble, so the
        // turn is registered as owner-initiated. The overlay only exists while
        // the accessibility service is bound, which is the grant this host
        // checks; when it is off, the host refuses and the screen explains.
        BubbleRequestHost.attach(::openForOwnerRequest)
        // alert-actions follow-up: a finished alert interaction shows its
        // answer in the same panel; a hidden bubble declines and the process
        // fallback posts the notification.
        AlertAnswerHost.attach(::offerAlertAnswer)
        // alert-actions T5: "Abrir" on a message alert leaves a pending
        // suggestion; the overlay consumes it when the target app is in front
        // and the bubble can show the chip. A new offer replaces the old one.
        SuggestionBubbleHost.attach(::onSuggestionAvailable)
        // notification-flow T3: newly analyzed alerts at the owner's level feed
        // the same chip/card; the listener is the only poller.
        InboxAlertHost.attach(::onAlertsAvailable)
        // The gate needs the owner's bubble and phone-control switches even
        // while the window is detached, so a pending suggestion can ask for
        // the temporary session without waiting for an attach.
        scope.launch {
            combine(
                settings.phoneBubbleEnabled,
                settings.phoneControlEnabled,
            ) { bubble, control -> bubble to control }
                .collect { (bubble, control) ->
                    bubbleEnabled = bubble
                    bubbleSettingsLoaded = true
                    phoneControlEnabled = control
                    updateInboxWindowAvailability()
                    onSuggestionAvailable()
                    onAlertsAvailable()
                }
        }
    }

    /** Adds the window when the gate turns on, removes it when it turns off. */
    fun setVisible(show: Boolean) {
        if (show == visible) return
        visible = show
        if (show) attach() else detach()
    }

    /**
     * Opens the panel in dictation for a launch of the system assistant
     * (assistant-key T1).
     *
     * The accessibility service has already marked a temporary session, so the
     * window may be attached here even when the owner's bubble icon is off.
     * Expanding undocks first (T10) and nothing shows the keyboard: T16 keeps
     * the IME owner's choice. Dictation then runs through the same
     * [onMicTapped] path as the Dictar button, including the RECORD_AUDIO flow
     * and the T22 recognizer fallback.
     *
     * @param onSessionEnded invoked once when the owner collapses this panel;
     *   the service clears the temporary override and the visibility gate hides
     *   the bubble again unless the owner's setting keeps it.
     * @return true when the panel is up and listening.
     */
    fun openForAssistantDictation(onSessionEnded: () -> Unit): Boolean {
        assistantSessionEnded = onSessionEnded
        if (!visible) setVisible(true)
        if (!visible) {
            // No window means no session to end later; the service clears the
            // temporary gate and the activity falls back to the app hint.
            assistantSessionEnded = null
            return false
        }
        if (mode == BubbleMode.COLLAPSED) expand()
        onMicTapped()
        return true
    }

    /**
     * Opens the panel and sends a request started outside the bubble
     * (phone-dashboard T2: the Dashboard's "Optimizar teléfono" button).
     *
     * The request uses [BubbleChatController.send] — the same path as a typed
     * draft — so `OwnerTurnRegistry` registers the turn as owner-initiated,
     * which is what approvals rely on. A request started while the gate has the
     * bubble hidden brings up a session-only panel: collapsing removes it again
     * so the owner's bubble setting stays respected.
     *
     * @return true when the panel is up and the request was accepted.
     */
    fun openForOwnerRequest(text: String): Boolean {
        val request = text.trim()
        if (request.isEmpty()) return false
        if (!visible) {
            setVisible(true)
            if (!visible) return false
            ownerRequestSessionOnly = true
        }
        if (mode == BubbleMode.COLLAPSED) expand()
        // Same preparation as a typed send: a spoken loop from a previous
        // request must not keep the microphone open, and a late transcript may
        // not land in the new request.
        cancelConfirmLoop()
        stopTts()
        abandonVoice(render = true)
        input?.setText("")
        dictatedDraft = false
        requestOrigin = BubbleRequestOrigin.TYPED
        IduPiClientProvider.configureFromStorage(service)
        controller.send(request)
        return true
    }

    /**
     * alert-actions follow-up: an alert interaction the owner started finished
     * (done or failed). Expand the same panel a bubble turn uses and render its
     * final answer, loading the turn by `interaction.turnId` for the full
     * request/steps/answer rendering. The interaction's own answer/failure is
     * the fallback when the turn cannot be read. False means the bubble is not
     * available (disabled, keyguard, accessibility off) and the notification
     * fallback runs.
     */
    private fun offerAlertAnswer(item: InboxItem, interaction: InboxInteraction): Boolean {
        if (!visible) return false
        scope.launch {
            if (mode == BubbleMode.COLLAPSED) expand()
            val turnId = interaction.turnId?.trim().orEmpty()
            val turn = if (turnId.isEmpty()) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    runCatching { IduPiClientProvider.client.getPhoneAgentTurn(turnId, 0) }
                        .getOrNull()
                }
            }
            if (turn != null &&
                turn.status == PhoneAgentTurnStatus.DONE &&
                turn.answer.isNotBlank()
            ) {
                controller.showExternalTurn(turn, interaction.instruction)
            } else {
                controller.showExternalResult(
                    request = interaction.instruction,
                    answer = interaction.answer,
                    failure = interaction.error,
                )
            }
        }
        return true
    }

    // --- suggested reply after "Abrir" (T5) -------------------------------

    /**
     * Wake point for the pending suggestion: the host attached, a new offer
     * arrived, the settings changed, the target window reached the foreground
     * or the bubble changed mode/visibility. Restarts the retry loop so the
     * first check is immediate; `Abrir` is tapped while IDUPI is still in
     * front, so the first attempts normally wait.
     */
    fun onSuggestionAvailable() {
        // The host can wake from the listener's IO thread; the overlay owns
        // Views and a WindowManager and must run on the main thread.
        scope.launch { onSuggestionAvailableNow() }
    }

    private fun onSuggestionAvailableNow() {
        val offer = SuggestionBubbleHost.peek() ?: return
        Log.i(SUGGESTION_TAG, "wake pending package=${offer.packageName}")
        schedulePendingExpiry(offer)
        pendingRetryJob?.cancel()
        pendingRetryJob = scope.launch {
            val startedAt = SystemClock.uptimeMillis()
            while (isActive) {
                val current = SuggestionBubbleHost.peek() ?: return@launch
                if (SuggestionOfferPolicy.expired(current, SystemClock.uptimeMillis())) {
                    dropPending(SuggestionDropReason.EXPIRED)
                    return@launch
                }
                when (val decision = pendingDecision(current)) {
                    SuggestionDecision.Wait -> Unit
                    SuggestionDecision.Show -> {
                        consumePending(current)
                        return@launch
                    }
                    SuggestionDecision.RequestTemporarySession ->
                        requestTemporarySuggestionSession()
                    is SuggestionDecision.Drop -> {
                        dropPending(decision.reason)
                        return@launch
                    }
                }
                if (SystemClock.uptimeMillis() - startedAt >=
                    SuggestionOfferPolicy.RETRY_WINDOW_MILLIS
                ) {
                    Log.i(SUGGESTION_TAG, "retry window ended; waiting for a bubble change")
                    return@launch
                }
                delay(SuggestionOfferPolicy.RETRY_MILLIS)
            }
        }
    }

    /** Accessibility window change: the opened app reached the foreground. */
    fun onForegroundPackageChanged(packageName: String) {
        val offer = SuggestionBubbleHost.peek() ?: return
        if (offer.packageName.isNotEmpty() && offer.packageName == packageName) {
            Log.i(SUGGESTION_TAG, "target package foreground")
            onSuggestionAvailable()
        }
    }

    private fun pendingDecision(offer: SuggestionOffer): SuggestionDecision {
        // Never pop a chip anchored to a circle that is moving.
        if (dragging) return SuggestionDecision.Wait
        val now = SystemClock.uptimeMillis()
        val foreground = targetInForeground(offer.packageName)
        val decision = SuggestionOfferPolicy.decide(
            offer = offer,
            nowMillis = now,
            targetForeground = foreground,
            bubbleVisible = visible && root != null,
            bubbleExpanded = mode == BubbleMode.EXPANDED,
            bubbleEnabled = bubbleEnabled,
            phoneControlEnabled = phoneControlEnabled,
            keyguardLocked = isKeyguardLocked(),
            accessibilityConnected = AccessibilityControlState.connected,
        )
        val wait = when {
            decision != SuggestionDecision.Wait -> null
            mode == BubbleMode.EXPANDED -> "panel open"
            !visible || root == null -> "bubble not attached"
            !SuggestionOfferPolicy.ready(offer, now) && !foreground -> "target not foreground"
            else -> null
        }
        if (wait != null && wait != lastPendingWait) {
            Log.i(SUGGESTION_TAG, "pending waiting: $wait")
        }
        lastPendingWait = wait
        return decision
    }

    /** Claims the offer and shows it as a chip, then as a card row. */
    private fun consumePending(offer: SuggestionOffer) {
        if (!SuggestionBubbleHost.takeIfSame(offer)) return
        pendingRetryJob?.cancel()
        pendingRetryJob = null
        pendingExpiryJob?.cancel()
        pendingExpiryJob = null
        lastPendingWait = null
        Log.i(SUGGESTION_TAG, "suggestion consumed package=${offer.packageName}")
        reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = offer
        presentCue(offer.text)
    }

    /**
     * notification-flow T3: newly analyzed alerts wait in [InboxAlertHost].
     * This is the single wake point (host attach, the listener's offer, a
     * bubble visibility/mode change or the settings changing).
     */
    fun onAlertsAvailable() {
        // The notification listener offers alerts from its IO poller; Views
        // and WindowManager calls belong to the main thread.
        scope.launch { onAlertsAvailableNow() }
    }

    private fun onAlertsAvailableNow() {
        val alerts = InboxAlertHost.pending()
        syncActiveSuggestionWithAlerts(alerts)
        if (alerts.isEmpty()) {
            // The listener can drop the last row (handled in Alertas) without a
            // card action; keep the F1 row, badge and temporary session in sync.
            if (cueCount() == 0) {
                if (suggestionState == SuggestionBubbleState.BADGE ||
                    suggestionState == SuggestionBubbleState.CARD
                ) {
                    refreshCueAfterRemoval()
                }
            } else if (cardRoot != null) {
                rebuildBubbleCard()
            } else {
                renderPill()
            }
            return
        }
        val newItem = alerts.firstOrNull { it.noticeIdentity() !in shownAlertIds }
        if (newItem != null && cardRoot != null) {
            shownAlertIds += newItem.noticeIdentity()
            rebuildBubbleCard()
        } else if (newItem != null && visible && root != null && mode == BubbleMode.COLLAPSED) {
            shownAlertIds += newItem.noticeIdentity()
            presentCue(InboxAlertPolicy.chipText(newItem))
        }
        ensureAlertsCue(alerts)
        if (visible && root != null && mode == BubbleMode.COLLAPSED) {
            if (cardRoot != null) {
                if (newItem == null) rebuildBubbleCard()
            } else {
                renderPill()
            }
        }
    }

    /** Auto-updates the open F1 suggestion if newer messages in the same chat refreshed it. */
    private fun syncActiveSuggestionWithAlerts(alerts: List<InboxItem>) {
        val current = f1Suggestion ?: return
        if (reformulatingSuggestion || current.conversation.isBlank()) return
        val targetKey = InboxConversationNormalizer.matchKey(
            current.app.ifBlank { InboxApp.appIdFor(current.packageName) },
            current.conversation,
        )
        val match = alerts.firstOrNull { item ->
            InboxConversationNormalizer.matchKey(item.app, item.conversation) == targetKey &&
                item.stackSuggestedReply.isNotBlank()
        } ?: return
        val updated = match.stackSuggestedReply.trim()
        if (updated.isEmpty() || updated == current.text) return
        if (previousSuggestionReplies.any { it.equals(updated, ignoreCase = true) }) return
        f1Suggestion = current.copy(text = updated)
        if (cardRoot != null) rebuildBubbleCard()
    }

    /** Passive inbox arrivals never open a temporary bubble while it is disabled. */
    private fun ensureAlertsCue(alerts: List<InboxItem>) {
        if (alerts.isEmpty()) return
        val decision = SuggestionOfferPolicy.gate(
            ready = true,
            bubbleVisible = visible && root != null,
            bubbleExpanded = mode == BubbleMode.EXPANDED,
            bubbleEnabled = bubbleEnabled,
            phoneControlEnabled = phoneControlEnabled,
            keyguardLocked = isKeyguardLocked(),
            accessibilityConnected = AccessibilityControlState.connected,
        )
        when (decision) {
            SuggestionDecision.Show -> {
                if (suggestionState == SuggestionBubbleState.IDLE ||
                    suggestionState == SuggestionBubbleState.CONSUMED
                ) {
                    suggestionState = SuggestionBubbleState.BADGE
                    renderPill()
                    scheduleDock()
                }
            }
            SuggestionDecision.RequestTemporarySession -> Unit
            SuggestionDecision.Wait -> Unit
            is SuggestionDecision.Drop -> Unit
        }
    }

    /** Shared wiggle + 3 s chip + count badge for F1 suggestions and alerts. */
    private fun presentCue(chipText: String) {
        val text = chipText.trim()
        if (text.isEmpty()) return
        if (!visible || root == null || mode != BubbleMode.COLLAPSED) return
        if (cardRoot != null) {
            rebuildBubbleCard()
            return
        }
        // A docked circle would hide half the chip; bring it back for the cue.
        cancelDock()
        hideChipWindow()
        suggestionText = text
        suggestionState = SuggestionBubbleStateMachine.reduce(
            suggestionState,
            SuggestionBubbleEvent.ARM,
        )
        renderPill()
        playWiggle()
        suggestionJob?.cancel()
        suggestionJob = scope.launch {
            delay(SUGGESTION_WIGGLE_MILLIS)
            if (suggestionState != SuggestionBubbleState.ARMED) return@launch
            suggestionState = SuggestionBubbleStateMachine.reduce(
                suggestionState,
                SuggestionBubbleEvent.CHIP_SHOWN,
            )
            showSuggestionChip()
            renderPill()
            delay(SUGGESTION_CHIP_MILLIS)
            if (suggestionState != SuggestionBubbleState.CHIP) return@launch
            suggestionState = SuggestionBubbleStateMachine.reduce(
                suggestionState,
                SuggestionBubbleEvent.CHIP_TIMEOUT,
            )
            hideChipWindow()
            renderPill()
            scheduleDock()
        }
    }

    /** Drops the pending offer with a logged reason; the shown cue is untouched. */
    private fun dropPending(reason: SuggestionDropReason) {
        val offer = SuggestionBubbleHost.peek() ?: return
        if (!SuggestionBubbleHost.dropIfSame(offer)) return
        Log.i(SUGGESTION_TAG, "pending dropped: ${reason.logValue}")
        pendingRetryJob?.cancel()
        pendingRetryJob = null
        pendingExpiryJob?.cancel()
        pendingExpiryJob = null
        lastPendingWait = null
        if (temporarySuggestionSession && cueCount() == 0) endTemporarySuggestionSession()
    }

    /** One watchdog even when the fast loop already stopped. */
    private fun schedulePendingExpiry(offer: SuggestionOffer) {
        pendingExpiryJob?.cancel()
        val elapsed = SystemClock.uptimeMillis() - offer.createdAtMillis
        val remaining = (SuggestionOfferPolicy.EXPIRY_MILLIS - elapsed).coerceAtLeast(0L)
        pendingExpiryJob = scope.launch {
            delay(remaining)
            if (SuggestionBubbleHost.peek() == offer) {
                dropPending(SuggestionDropReason.EXPIRED)
            }
        }
    }

    /**
     * The owner's bubble setting is off: the service shows the bubble for this
     * suggestion only. The gate still requires phone control and accessibility,
     * and the service refuses while the keyguard is up.
     */
    private fun requestTemporarySuggestionSession() {
        if (temporarySuggestionSession) return
        if (requestTemporarySession?.invoke() != true) {
            Log.i(SUGGESTION_TAG, "temporary session refused")
            return
        }
        temporarySuggestionSession = true
        Log.i(SUGGESTION_TAG, "temporary session requested")
        temporarySessionJob?.cancel()
        temporarySessionJob = scope.launch {
            delay(SuggestionOfferPolicy.TEMPORARY_SESSION_MILLIS)
            Log.i(SUGGESTION_TAG, "temporary session expired")
            dropPending(SuggestionDropReason.EXPIRED)
            hideSuggestionWindows()
            reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = null
            suggestionText = ""
            suggestionState = SuggestionBubbleState.CONSUMED
            if (mode == BubbleMode.COLLAPSED) renderPill()
            endTemporarySuggestionSession()
        }
    }

    private fun endTemporarySuggestionSession() {
        temporarySessionJob?.cancel()
        temporarySessionJob = null
        if (!temporarySuggestionSession) return
        temporarySuggestionSession = false
        Log.i(SUGGESTION_TAG, "temporary session ended")
        endTemporarySession?.invoke()
    }

    private fun targetInForeground(packageName: String): Boolean {
        if (packageName.isEmpty()) return false
        val active = runCatching {
            service.rootInActiveWindow?.packageName?.toString()
        }.getOrNull()
        if (!active.isNullOrEmpty()) return active == packageName
        return runCatching {
            service.windows.firstOrNull { it.isActive }
                ?.root?.packageName?.toString() == packageName
        }.getOrDefault(false)
    }

    private fun isKeyguardLocked(): Boolean =
        runCatching { keyguardManager?.isKeyguardLocked == true }.getOrDefault(false)

    /** Manual entry always starts at Avisos, including the empty state. */
    private fun openSuggestionCard(fromChat: Boolean = false) {
        if (!visible || root == null || cardRoot != null) return
        val origin = if (fromChat) null else liquidAnchor()
        cancelDock()
        if (dockAnimator != null) {
            dockAnimator?.cancel()
            dockAnimator = null
            applyWindow(currentSpec(screenSize()))
        }
        suggestionJob?.cancel()
        suggestionJob = null
        suggestionState = SuggestionBubbleStateMachine.reduce(
            suggestionState,
            SuggestionBubbleEvent.TAP_BUBBLE,
        )
        hideChipWindow()
        noticesOpenedFromChat = fromChat
        showBubbleCard(animate = fromChat, origin = origin)
        renderPill()
    }

    private fun cueCount(): Int =
        InboxAlertHost.pending().size + if (f1Suggestion != null) 1 else 0

    /**
     * The F1 suggestion was copied/pasted: drop that row, keep any Navi rows
     * and their badge/card alive.
     */
    private fun consumeSuggestion() {
        suggestionJob?.cancel()
        suggestionJob = null
        reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = null
        suggestionText = ""
        lastPendingWait = null
        Log.i(SUGGESTION_TAG, "suggestion used")
        refreshCueAfterRemoval()
    }

    /** Recomputes the cue after a row left the pending list. */
    private fun refreshCueAfterRemoval() {
        val count = cueCount()
        if (count == 0 && cardRoot != null && !temporarySuggestionSession) {
            rebuildBubbleCard()
            renderPill()
            return
        }
        if (count == 0) {
            suggestionState = SuggestionBubbleState.CONSUMED
            suggestionText = ""
            hideSuggestionWindows()
            if (mode == BubbleMode.COLLAPSED) renderPill()
            scheduleDock()
            endTemporarySuggestionSession()
            return
        }
        hideChipWindow()
        if (cardRoot != null) {
            suggestionState = SuggestionBubbleState.CARD
            rebuildBubbleCard()
        } else {
            suggestionState = SuggestionBubbleState.BADGE
        }
        renderPill()
        scheduleDock()
    }

    /**
     * X, outside tap, a drag or opening the panel dismisses the F1 suggestion
     * and the chip, but keeps the Navi rows pending for the count badge.
     */
    private fun dismissSuggestion() {
        if (suggestionState == SuggestionBubbleState.IDLE) return
        suggestionJob?.cancel()
        suggestionJob = null
        hideSuggestionWindows()
        reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = null
        suggestionText = ""
        lastPendingWait = null
        val count = cueCount()
        suggestionState = if (count > 0) {
            SuggestionBubbleState.BADGE
        } else {
            SuggestionBubbleState.CONSUMED
        }
        Log.i(SUGGESTION_TAG, "suggestion dismissed pending=$count")
        if (mode == BubbleMode.COLLAPSED) renderPill()
        scheduleDock()
        if (count == 0) endTemporarySuggestionSession()
    }

    /**
     * A ~400 ms light wiggle plus one haptic tick. It only rotates the circle
     * about its centre, so the idle breathing scale keeps running and the
     * square window never clips the glass edge.
     */
    private fun playWiggle() {
        val circle = pill ?: return
        circle.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
        wiggleAnimator?.cancel()
        wiggleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SUGGESTION_WIGGLE_MILLIS
            addUpdateListener { animator ->
                val progress = animator.animatedValue as Float
                // A rotation about the centre never clips the circle inside its
                // square window; translation would lose the edge for 3 dp.
                circle.rotation = (sin(progress * PI * 4) * WIGGLE_DEGREES).toFloat()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    circle.rotation = 0f
                }
            })
            start()
        }
    }

    private fun showSuggestionChip() {
        if (chipView != null) return
        val screen = screenSize()
        val layout = SuggestionChipPolicy.layout(screen.first)
        val chip = TextView(service).apply {
            text = suggestionText
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = layout.maxLines
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = glassSurface(
                fill = style.panelFill,
                radiusDp = SUGGESTION_CHIP_CORNER_DP,
                strokeColor = style.panelRim,
            )
        }
        chip.measure(
            View.MeasureSpec.makeMeasureSpec(layout.maxWidthPx, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screen.second, View.MeasureSpec.AT_MOST),
        )
        val width = chip.measuredWidth.coerceAtLeast(1)
        val height = chip.measuredHeight.coerceAtLeast(1)
        val spot = anchoredPosition(width, height)
        val layoutParams = WindowManager.LayoutParams(
            width,
            height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            BASE_FLAGS or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = spot.first
            y = spot.second
        }
        chipView = chip
        try {
            windowManager.addView(chip, layoutParams)
            Log.i(SUGGESTION_TAG, "chip shown")
        } catch (error: Exception) {
            // The dot still arrives when the chip times out: the owner keeps a
            // way into the suggestion even if this window cannot be drawn.
            Log.w(SUGGESTION_TAG, "chip failed: ${error.javaClass.simpleName}")
            chipView = null
        }
    }

    /**
     * The compact Navi list card: the F1 suggestion plus pending alerts, at
     * most four rows visible with a scroll for the rest. It lives in the same
     * full-screen, non-focusable window as the old suggestion card, so an
     * outside tap dismisses it while the chat keeps the input focus that
     * "Pegar" needs.
     */
    private fun showBubbleCard(animate: Boolean = false, origin: LiquidAnchor? = null) {
        if (cardRoot != null) return
        val screen = screenSize()
        val spec = panelSpec(BubblePage.NOTICES, screen)
        val spot = expandedPosition(spec, screen, anchorToBubble = origin != null)
        val rootView = BubbleRootLayout(service).apply {
            onOutsideTouch = { closeNoticesCard() }
            blockPanelTouch = { liquidMotion.opening }
        }
        val card = createPanelFrame(BubblePage.NOTICES)
        val rows = LinearLayout(service).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(service).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(
                rows,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT),
            )
        }
        renderNoticeRows(rows)
        card.addView(scroll)
        rootView.addView(card)
        val layoutParams = WindowManager.LayoutParams(
            spec.width,
            spec.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            spec.flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = spot.first
            y = spot.second
        }
        // Keep the origin sharp while the mesh pulls out of the circle.
        applyBlur(layoutParams, expanded = origin == null)
        try {
            windowManager.addView(rootView, layoutParams)
        } catch (error: Exception) {
            Log.w(SUGGESTION_TAG, "card failed: ${error.javaClass.simpleName}")
            noticesOpenedFromChat = false
            suggestionState = if (cueCount() > 0) SuggestionBubbleState.BADGE else SuggestionBubbleState.IDLE
            scheduleDock()
            return
        }
        cardRoot = rootView
        noticesRows = rows
        panelPosition = spot
        if (origin == null) {
            root?.visibility = View.INVISIBLE
            if (animate) animatePageIn(scroll, BubblePage.NOTICES)
        } else {
            pillLiquid?.drainForOpen()
            liquidMotion.open(
                panel = card,
                anchor = origin,
                style = style,
                cornerRadiusPx = dp(PANEL_CORNER_DP).toFloat(),
                onProgress = { progress ->
                    val baseAlpha = if (docked) style.dockedAlpha else 1f
                    pill?.alpha = baseAlpha * (1f - BubbleLiquidMorph.smoothstep(0.02f, 0.22f, progress))
                },
                onSettled = {
                    pill?.alpha = if (docked) style.dockedAlpha else 1f
                    if (cardRoot === rootView) {
                        root?.visibility = View.INVISIBLE
                        applyBlur(layoutParams, expanded = true)
                        runCatching { windowManager.updateViewLayout(rootView, layoutParams) }
                    }
                },
            )
        }
        Log.i(SUGGESTION_TAG, "card opened rows=${cueCount()}")
    }

    private fun renderNoticeRows(rows: LinearLayout) {
        rows.removeAllViews()
        val alerts = InboxAlertHost.pending()
        val suggestion = f1Suggestion
        rows.gravity = if (alerts.isEmpty() && suggestion == null) Gravity.CENTER else Gravity.TOP
        alerts.forEachIndexed { index, item ->
            if (index > 0) rows.addView(cardSeparator())
            val row = InboxAlertPolicy.rowOf(
                item,
                ReplyActionRegistry.has(inboxConversationKey(item.app, item.conversation)),
                InboxAlertHost.stackedMessages(inboxConversationKey(item.app, item.conversation)),
            )
            rows.addView(buildAlertCardRow(item, row))
        }
        suggestion?.let { offer ->
            if (alerts.isNotEmpty()) rows.addView(cardSeparator())
            rows.addView(buildSuggestionCardRow(offer))
        }
        if (alerts.isEmpty() && suggestion == null) {
            rows.addView(TextView(service).apply {
                text = "No tienes avisos pendientes."
                setTextColor(style.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(22), dp(4), dp(18))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
            })
        }

    }

    /** Alert changes do not replace the window, header or scroll container. */
    private fun rebuildBubbleCard() {
        noticesRows?.let(::renderNoticeRows)
    }

    private fun buildPageTabs(current: BubblePage): View {
        val tabs = BubblePageTabs(service, current, style.panelRim, ::switchPage).apply {
            orientation = LinearLayout.HORIZONTAL
            background = glassSurface(style.inputFill, radiusDp = 15, strokeColor = style.glassOutline)
        }
        for (page in BubblePage.entries) {
            tabs.addView(ImageView(service).apply {
                val notices = page == BubblePage.NOTICES
                setImageResource(if (notices) R.drawable.ic_bubble_notices else R.drawable.ic_bubble_chat)
                contentDescription = if (notices) "Avisos" else "Chat"
                imageTintList = ColorStateList.valueOf(if (page == current) style.textPrimary else style.textSecondary)
                scaleType = ImageView.ScaleType.CENTER
                isSelected = page == current
                isFocusable = true
                layoutParams = LinearLayout.LayoutParams(dp(HEADER_ICON_DP), dp(HEADER_ICON_DP))
                setOnClickListener { tabs.select(page) }
            })
        }
        return tabs
    }

    private fun switchPage(page: BubblePage) {
        when (page) {
            BubblePage.CHAT -> if (cardRoot != null) expand(fromNotices = true)
            BubblePage.NOTICES -> if (mode == BubbleMode.EXPANDED) {
                collapse(keepFollowing = true, endSession = false)
                openSuggestionCard(fromChat = true)
            }
        }
    }

    private fun closeNoticesCard() {
        val notices = cardRoot as? ViewGroup ?: return
        val endSession = noticesOpenedFromChat
        liquidPhysics.setTargetFill(BubbleLiquidPhysics.DRAINED_FILL)
        liquidMotion.close(
            panel = notices.getChildAt(0),
            anchor = liquidAnchor(),
            style = style,
            cornerRadiusPx = dp(PANEL_CORNER_DP).toFloat(),
            onProgress = { progress ->
                val baseAlpha = if (docked) style.dockedAlpha else 1f
                pill?.alpha = baseAlpha * (1f - BubbleLiquidMorph.smoothstep(0.02f, 0.22f, progress))
            },
            onAbsorbed = {
                pill?.alpha = if (docked) style.dockedAlpha else 1f
                pillLiquid?.absorbFromClose(cueCount() > 0, chatState.isBusy)
            },
        )
        hideNoticesForNavigation()
        renderPill()
        scheduleDock()
        if (endSession) endPanelOnlySession()
    }

    private fun hideNoticesForNavigation() {
        hideSuggestionWindows()
        suggestionState = if (cueCount() > 0) SuggestionBubbleState.BADGE else SuggestionBubbleState.IDLE
    }

    private fun animatePageIn(view: View, page: BubblePage) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        view.alpha = 0.45f
        view.translationX = dp(20).toFloat() * if (page == BubblePage.CHAT) 1 else -1
        view.animate()
            .alpha(1f)
            .translationX(0f)
            .setDuration(220L)
            .setInterpolator(PathInterpolator(0.2f, 0.8f, 0.2f, 1f))
            .start()
    }

    private fun buildAlertCardRow(item: InboxItem, row: InboxAlertRow): View {
        val swipeRow = AlertSwipeRow(
            context = service,
            style = style,
            onDismiss = { dismissAlertFromRow(item) },
        )
        val column = swipeRow.content
        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(service).apply {
                text = row.appLabel
                setTextColor(style.primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                setPadding(0, 0, dp(6), 0)
            },
        )
        header.addView(
            TextView(service).apply {
                text = row.title
                setTextColor(style.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        header.addView(
            TextView(service).apply {
                text = if (row.stackCount == 1) "1 mensaje" else "${row.stackCount} mensajes"
                setTextColor(style.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            },
        )
        column.addView(header)
        if (row.summary.isNotEmpty()) {
            column.addView(
                TextView(service).apply {
                    text = row.summary
                    setTextColor(style.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 4
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2), 0, dp(2))
                },
            )
        }
        val actions = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(
            cardAction("Responder", filled = true, enabled = row.canRespond) {
                respondToAlert(item)
            },
        )
        actions.addView(
            cardAction("Abrir", filled = false, enabled = row.canOpen) {
                openAlertFromRow(item)
            },
        )
        actions.addView(
            cardAction("Copiar", filled = false, enabled = row.canCopy) {
                copyAlertRow(item)
            },
        )
        column.addView(actions)
        return swipeRow
    }

    private fun buildSuggestionCardRow(offer: SuggestionOffer): View {
        val swipeRow = AlertSwipeRow(
            context = service,
            style = style,
            onDismiss = { dismissSuggestionRow() },
            onReformulate = { reformulateSuggestion() },
            dismissActionLabel = "Descartar sugerencia",
            reformulateActionLabel = "Reformular sugerencia",
        ).apply {
            isSwipeEnabled = !reformulatingSuggestion
        }
        val column = swipeRow.content
        val preset = offer.app.takeIf { it.isNotBlank() }?.let { appLabelForId(it) }
            ?: offer.packageName
        val header = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(
            TextView(service).apply {
                text = if (preset.isBlank()) "Sugerencia" else "Sugerencia · $preset"
                setTextColor(style.primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
        )
        header.addView(
            TextView(service).apply {
                text = if (reformulatingSuggestion) "Reformulando…" else "◀ reformular · descartar ▶"
                setTextColor(if (reformulatingSuggestion) style.primary else style.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
                alpha = if (reformulatingSuggestion) 0.95f else 0.7f
            },
        )
        column.addView(header)
        column.addView(
            TextView(service).apply {
                text = if (reformulatingSuggestion) "Generando una nueva opción…" else offer.text
                setTextColor(if (reformulatingSuggestion) style.textSecondary else style.textPrimary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                maxLines = 6
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, dp(2))
            },
        )
        val actions = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        actions.addView(
            cardAction("Copiar", filled = false, enabled = !reformulatingSuggestion) { copySuggestion() },
        )
        actions.addView(
            cardAction("Pegar", filled = true, enabled = !reformulatingSuggestion) { pasteSuggestion() },
        )
        column.addView(actions)
        return swipeRow
    }

    /** Dismisses only the F1 suggestion row (swipe right), preserving remaining alerts. */
    private fun dismissSuggestionRow() {
        reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = null
        suggestionText = ""
        lastPendingWait = null
        Log.i(SUGGESTION_TAG, "suggestion row dismissed")
        refreshCueAfterRemoval()
    }

    /** Requests an alternative wording for the current recommended reply (swipe left). */
    private fun reformulateSuggestion() {
        val offer = f1Suggestion ?: return
        if (reformulatingSuggestion) return
        val resolvedApp = offer.app.ifBlank {
            offer.packageName.takeIf { it.isNotBlank() }?.let(InboxApp::appIdFor).orEmpty()
        }.ifBlank { "whatsapp" }
        val resolvedConversation = InboxConversationNormalizer.cleanConversation(offer.conversation)
            .ifBlank { resolvedApp }
        reformulatingSuggestion = true
        rebuildBubbleCard()
        reformulateJob?.cancel()
        reformulateJob = scope.launch {
            try {
                val fresh = withContext(Dispatchers.IO) {
                    IduPiClientProvider.configureFromStorage(service)
                    IduPiClientProvider.client.reformulateInboxReply(
                        app = resolvedApp,
                        conversation = resolvedConversation,
                        currentReply = offer.text,
                        previousReplies = previousSuggestionReplies.toList(),
                    )
                }
                if (f1Suggestion != offer) return@launch
                if (fresh.isBlank()) {
                    Toast.makeText(service, "No se pudo reformular la sugerencia.", Toast.LENGTH_SHORT)
                        .show()
                } else {
                    if (previousSuggestionReplies.none { it.equals(offer.text, ignoreCase = true) }) {
                        previousSuggestionReplies.add(offer.text)
                        if (previousSuggestionReplies.size > 5) previousSuggestionReplies.removeAt(0)
                    }
                    f1Suggestion = offer.copy(text = fresh)
                    suggestionText = fresh
                    Log.i(SUGGESTION_TAG, "suggestion reformulated app=$resolvedApp")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(SUGGESTION_TAG, "suggestion reformulate failed: ${error.javaClass.simpleName}")
                Toast.makeText(service, "No se pudo reformular la sugerencia.", Toast.LENGTH_SHORT)
                    .show()
            } finally {
                reformulatingSuggestion = false
                if (cardRoot != null) rebuildBubbleCard()
            }
        }
    }


    /** Compact glass/filled action used inside the Navi card rows. */
    private fun cardAction(
        label: String,
        filled: Boolean,
        enabled: Boolean,
        onClick: () -> Unit,
    ): TextView = TextView(service).apply {
        text = label
        setTextColor(if (filled) style.onPrimary else style.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(9), dp(5), dp(9), dp(5))
        background = if (filled) {
            rounded(style.primary, radiusDp = 14)
        } else {
            glassSurface(
                fill = style.inputFill,
                radiusDp = 14,
                strokeColor = style.glassOutline,
            )
        }
        alpha = if (enabled) 1f else 0.45f
        isClickable = enabled
        isEnabled = enabled
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = dp(6) }
        setOnClickListener { if (enabled) onClick() }
    }

    private fun cardSeparator(): View = View(service).apply {
        setBackgroundColor(BubbleGlassStyle.withAlpha(style.textPrimary, 0.14f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1),
        ).apply {
            topMargin = dp(2)
            bottomMargin = dp(2)
        }
    }

    /** One-tap "Responder": quick reply + close the whole conversation. */
    private fun respondToAlert(item: InboxItem) {
        val key = inboxConversationKey(item.app, item.conversation)
        val reply = item.stackSuggestedReply
        if (reply.isBlank()) return
        Log.i(SUGGESTION_TAG, "alert respond app=${item.app}")
        scope.launch {
            val sent = withContext(Dispatchers.IO) {
                runCatching { ReplyActionRegistry.send(service, key, reply) }.getOrDefault(false)
            }
            if (!sent) {
                Log.i(SUGGESTION_TAG, "alert respond failed app=${item.app}")
                Toast.makeText(service, "No se pudo enviar la respuesta.", Toast.LENGTH_SHORT)
                    .show()
                return@launch
            }
            withContext(Dispatchers.IO) { markConversationHandled(item) }
            Toast.makeText(service, "Respuesta enviada", Toast.LENGTH_SHORT).show()
            clearAlertConversation(key)
        }
    }

    /** "Abrir": the F1 notification-like path, then handled. */
    private fun openAlertFromRow(item: InboxItem) {
        val key = inboxConversationKey(item.app, item.conversation)
        val opened = AlertOpener.openExisting(service, key, item.notificationKey)
        val launched = if (!opened) {
            AlertOpener.launchPackage(service, item.packageName)
        } else {
            false
        }
        if (!opened && !launched) {
            Log.i(SUGGESTION_TAG, "alert open failed app=${item.app}")
            Toast.makeText(service, "No se pudo abrir la app.", Toast.LENGTH_SHORT).show()
            return
        }
        if (!opened) {
            Toast.makeText(
                service,
                "El aviso original ya no está disponible; se abrió la app.",
                Toast.LENGTH_SHORT,
            ).show()
        }
        clearAlertConversation(key)
        scope.launch {
            val suggestion = withContext(Dispatchers.IO) {
                markConversationHandled(item, lookUpSuggestion = true)
            }
            if (suggestion != null) offerOpenedSuggestion(suggestion)
        }
    }

    /**
     * T7b follow-up: "Abrir" must arm the bubble like Alertas does. The row
     * can be an older or superseded member of a burst, so when it carries no
     * suggestion the newest READY item of the conversation is fetched.
     */
    private suspend fun resolveOpenedSuggestion(item: InboxItem): InboxItem? {
        if (ReadySuggestionPolicy.isEligible(item)) return item
        if (item.stackSuggestedReply.isNotBlank()) return null
        return withContext(Dispatchers.IO) {
            runCatching {
                IduPiClientProvider.configureFromStorage(service)
                IduPiClientProvider.client.getInboxItems(SUGGESTION_LOOKUP_LIMIT)
            }.getOrNull()?.let {
                ReadySuggestionPolicy.newest(it, item.app, item.conversation)
            }
        }
    }

    private fun offerOpenedSuggestion(item: InboxItem) {
        val preset = InboxApp.fromId(item.app) ?: InboxApp.fromPackageName(item.packageName)
        SuggestionBubbleHost.offer(
            text = item.stackSuggestedReply,
            packageName = item.packageName.ifBlank { preset?.packageName.orEmpty() },
            app = item.app,
            conversation = item.conversation,
        )
        Log.i(SUGGESTION_TAG, "offer after alert open app=${item.app}")
    }

    private suspend fun markConversationHandled(
        item: InboxItem,
        lookUpSuggestion: Boolean = false,
    ): InboxItem? {
        try {
            val local = InboxLocalNoticesProvider.notices
            val captured = local.conversationItems(inboxConversationKey(item.app, item.conversation))
            local.dismiss(captured + item)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(SUGGESTION_TAG, "local alert could not be handled: ${error.javaClass.simpleName}")
        }
        if (item.isLocalNotice()) return null
        val suggestion = if (lookUpSuggestion) resolveOpenedSuggestion(item) else null
        try {
            IduPiClientProvider.configureFromStorage(service)
            IduPiClientProvider.client.setInboxConversationState(
                item.app,
                item.conversation,
                InboxItemState.HANDLED,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(SUGGESTION_TAG, "alert state update failed app=${item.app}")
        }
        return suggestion
    }

    private val dismissingAlerts = mutableSetOf<String>()

    private fun dismissAlertFromRow(item: InboxItem) {
        val key = inboxConversationKey(item.app, item.conversation)
        scope.launch {
            if (!dismissingAlerts.add(key)) return@launch
            try {
                val local = InboxLocalNoticesProvider.notices
                val captured = local.conversationItems(key)
                local.dismiss(captured + item)
                clearAlertConversation(key)
                if (!item.isLocalNotice()) {
                    try {
                        withContext(Dispatchers.IO) {
                            IduPiClientProvider.configureFromStorage(service)
                            IduPiClientProvider.client.setInboxConversationState(
                                item.app,
                                item.conversation,
                                InboxItemState.DISMISSED,
                            )
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(SUGGESTION_TAG, "remote alert dismissal failed: ${error.javaClass.simpleName}")
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(SUGGESTION_TAG, "alert dismissal failed: ${error.javaClass.simpleName}")
                Toast.makeText(service, "No se pudo descartar el aviso.", Toast.LENGTH_SHORT).show()
            } finally {
                dismissingAlerts.remove(key)
            }
        }
    }

    /** Copies one alert row; copying never handles the conversation. */
    private fun copyAlertRow(item: InboxItem) {
        val text = item.stackSummary.ifBlank { item.stackSuggestedReply }.ifBlank { item.text }
        if (text.isBlank()) return
        if (copyText(text)) {
            Log.i(SUGGESTION_TAG, "alert copy ok app=${item.app}")
            Toast.makeText(service, "Sugerencia copiada", Toast.LENGTH_SHORT).show()
        } else {
            Log.i(SUGGESTION_TAG, "alert copy failed app=${item.app}")
            Toast.makeText(service, "No se pudo copiar la sugerencia.", Toast.LENGTH_SHORT)
                .show()
        }
    }

    private fun clearAlertConversation(conversationKey: String) {
        InboxAlertHost.removeConversation(conversationKey)
        InboxConversationClosures.publish(conversationKey)
        val suggestion = f1Suggestion
        if (suggestion != null &&
            suggestion.conversation.isNotBlank() &&
            inboxConversationKey(suggestion.app, suggestion.conversation) == conversationKey
        ) {
            reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        previousSuggestionReplies.clear()
        f1Suggestion = null
        }
        Log.i(SUGGESTION_TAG, "alert cleared pending=${InboxAlertHost.pending().size}")
        refreshCueAfterRemoval()
    }

    private fun appLabelForId(appId: String): String =
        com.idupi.app.domain.model.InboxApp.labelFor(appId)

    /**
     * Next to the circle on the side with room; centred under it when neither
     * side fits (small displays). Vertically centred on the circle and kept on
     * screen.
     */
    private fun anchoredPosition(width: Int, height: Int): Pair<Int, Int> {
        val screen = screenSize()
        val size = pillSize()
        val gap = dp(8)
        val left = position.first
        val top = position.second
        val rightX = left + size + gap
        val x = when {
            rightX + width <= screen.first -> rightX
            left - gap - width >= 0 -> left - gap - width
            else -> ((screen.first - width) / 2).coerceAtLeast(0)
        }
        val y = (top + size / 2 - height / 2)
            .coerceIn(0, (screen.second - height).coerceAtLeast(0))
        return x to y
    }

    private fun copySuggestion() {
        val text = f1Suggestion?.text.orEmpty()
        if (copyText(text)) {
            Log.i(SUGGESTION_TAG, "copy ok")
            Toast.makeText(service, "Sugerencia copiada", Toast.LENGTH_SHORT).show()
        } else {
            Log.i(SUGGESTION_TAG, "copy failed")
            Toast.makeText(service, "No se pudo copiar la sugerencia.", Toast.LENGTH_SHORT).show()
        }
        consumeSuggestion()
    }

    /**
     * "Pegar" writes into the focused (or first) editable field of the app
     * behind through accessibility. When there is no field, the suggestion is
     * copied and the toast says so instead of failing silently.
     */
    private fun pasteSuggestion() {
        val text = f1Suggestion?.text.orEmpty()
        if (text.isEmpty()) return
        val pasted = runCatching { screenReader.append(text) }.getOrDefault(false)
        when {
            pasted -> {
                Log.i(SUGGESTION_TAG, "paste ok")
                Toast.makeText(service, "Sugerencia pegada", Toast.LENGTH_SHORT).show()
            }
            copyText(text) -> {
                Log.i(SUGGESTION_TAG, "paste fallback copy")
                Toast.makeText(
                    service,
                    "No hay un campo para pegar; la sugerencia quedó copiada.",
                    Toast.LENGTH_LONG,
                ).show()
            }
            else -> {
                Log.i(SUGGESTION_TAG, "paste failed")
                Toast.makeText(
                    service,
                    "No se pudo pegar ni copiar la sugerencia.",
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
        consumeSuggestion()
    }

    private fun copyText(text: String): Boolean {
        if (text.isEmpty()) return false
        val clipboard =
            service.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        return runCatching {
            clipboard.setPrimaryClip(ClipData.newPlainText("Sugerencia de IDUPI", text))
            true
        }.getOrDefault(false)
    }

    private fun hideChipWindow() {
        val view = chipView ?: return
        chipView = null
        runCatching { windowManager.removeView(view) }
    }

    private fun hideCardWindow() {
        noticesOpenedFromChat = false
        val view = cardRoot ?: return
        cardRoot = null
        if (liquidMotion.opening) liquidMotion.cancel()
        noticesRows = null
        runCatching { windowManager.removeView(view) }
        root?.visibility = View.VISIBLE
        pill?.alpha = if (liquidMotion.closing) 0f else if (docked) style.dockedAlpha else 1f
    }

    /** Removes the cue windows but leaves the state machine where it is. */
    private fun hideSuggestionWindows() {
        hideChipWindow()
        hideCardWindow()
        wiggleAnimator?.cancel()
        wiggleAnimator = null
        pill?.rotation = 0f
    }

    private fun removeSuggestionWindows() {
        hideSuggestionWindows()
    }

    /** Re-clamps the window after a rotation or a display-size change. */
    fun onConfigurationChanged() {
        if (!visible) return
        liquidMotion.cancel()
        // The suggestion windows are anchored to the old display; drop them
        // instead of leaving a chip floating at stale coordinates.
        dismissSuggestion()
        // A dock is measured against the old screen; drop it before re-clamping
        // so the next layout is always fully valid on the new display.
        undock(animate = false)
        val screen = screenSize()
        val spec = currentSpec(screen)
        if (mode == BubbleMode.COLLAPSED) {
            position = BubbleOverlayPosition.clamped(
                position.first,
                position.second,
                spec.width,
                spec.height,
                screen.first,
                screen.second,
            )
            position = BubbleOverlayPosition.snapped(
                position.first,
                position.second,
                spec.width,
                spec.height,
                screen.first,
                screen.second,
            )
            collapsedPosition = position
        } else {
            // The panel keeps the owner's chosen spot, re-clamped so a smaller
            // display after a rotation does not leave it half off-screen.
            val panel = BubbleOverlayPosition.panel(
                rememberedX = panelPosition?.first,
                rememberedY = panelPosition?.second,
                width = spec.width,
                height = spec.height,
                screenWidth = screen.first,
                screenHeight = screen.second,
                fallbackY = position.second,
            )
            position = panel
            panelPosition = panel
        }
        cancelIdleAnimation()
        rebuildContent()
        applyWindow(spec)
    }

    fun destroy() {
        BubbleRequestHost.detach()
        AlertAnswerHost.detach()
        SuggestionBubbleHost.detach()
        InboxAlertHost.setWindowVisible(false)
        if (InboxAlertHost.setBubbleRoutingActive(false)) QuietChannelManager.onBubbleAvailabilityChanged()
        InboxAlertHost.detach()
        dropPending(SuggestionDropReason.DESTROYED)
        endTemporarySuggestionSession()
        InboxAlertHost.clear()
        visible = false
        detach()
        if (OfflineVoiceRecorder.isRecording.value) {
            val appCtx = service.applicationContext
            Thread({ OfflineVoiceRecorder.stop(appCtx) }, "idupi-recorder-cleanup").start()
        }
        shutdownTts()
        scope.cancel()
    }

    // --- window lifecycle -------------------------------------------------

    private fun attach() {
        if (root != null) return
        val screen = screenSize()
        val spec = BubbleWindowSpecs.forMode(
            BubbleMode.COLLAPSED,
            BASE_FLAGS,
            screen.first,
            screen.second,
            density,
        )
        position = BubbleOverlayPosition.snapped(
            position.first,
            position.second,
            spec.width,
            spec.height,
            screen.first,
            screen.second,
        )
        collapsedPosition = position
        val view = BubbleRootLayout(service).apply {
            onBack = { handleFocusEvent(BubbleFocusEvent.BACK_PRESSED) }
            onOutsideTouch = { handleFocusEvent(BubbleFocusEvent.OUTSIDE_TOUCH) }
        }
        val layoutParams = WindowManager.LayoutParams(
            spec.width,
            spec.height,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            spec.flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = position.first
            y = position.second
            // The panel is focusable when expanded; resizing keeps the input
            // row above the keyboard instead of under it.
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED
        }
        root = view
        params = layoutParams
        mode = BubbleMode.COLLAPSED
        try {
            windowManager.addView(view, layoutParams)
        } catch (error: Exception) {
            Log.w(TAG, "could not add the bubble window: ${error.javaClass.simpleName}")
            root = null
            params = null
            visible = false
            return
        }
        rebuildContent()
        updateInboxWindowAvailability()
        startCollecting()
        // T23: the approval poll can now hand a messaging approval to the
        // bubble instead of posting a notification.
        ApprovalVoiceHost.attach(::offerVoiceApproval)
        // A suggestion offered while the bubble was hidden may now be ready.
        onSuggestionAvailable()
        onAlertsAvailable()
    }

    private fun detach() {
        InboxAlertHost.setWindowVisible(false)
        reformulateJob?.cancel()
        reformulateJob = null
        reformulatingSuggestion = false
        liquidMotion.cancel()
        // No new approval may be routed here while the window is going away;
        // an approval already in the loop falls back to the notification below.
        ApprovalVoiceHost.detach()
        // A session-only show dies with its window; the service clears the
        // temporary gate separately (assistant-key T1).
        assistantSessionEnded = null
        ownerRequestSessionOnly = false
        stateJob?.cancel()
        stateJob = null
        voiceJob?.cancel()
        voiceJob = null
        permissionJob?.cancel()
        permissionJob = null
        themeJob?.cancel()
        themeJob = null
        dockJob?.cancel()
        dockJob = null
        recordingJob?.cancel()
        recordingJob = null
        cancelIdleAnimation()
        dockAnimator?.cancel()
        dockAnimator = null
        suggestionJob?.cancel()
        suggestionJob = null
        wiggleAnimator?.cancel()
        wiggleAnimator = null
        removeSuggestionWindows()
        suggestionState = SuggestionBubbleState.IDLE
        suggestionText = ""
        // A suggestion-only bubble dies with the gate that hid it: the keyguard
        // or phone control going off also invalidates the pending offer.
        if (temporarySuggestionSession) {
            val reason = when {
                isKeyguardLocked() -> SuggestionDropReason.KEYGUARD
                !phoneControlEnabled -> SuggestionDropReason.PHONE_CONTROL_OFF
                else -> SuggestionDropReason.SESSION_ENDED
            }
            dropPending(reason)
            endTemporarySuggestionSession()
        }
        // T21/T23: the spoken loop and its speech die with the window; the
        // request text stays where the owner left it, and a routed approval
        // falls back to its notification.
        cancelConfirmLoop()
        stopTts()
        abandonVoice(render = false)
        controller.close()
        focusState = BubbleFocusState()
        val view = root ?: return
        root = null
        params = null
        docked = false
        dragging = false
        pill = null
        pillLiquid = null
        mark = null
        badge = null
        suggestionDot = null
        panel = null
        messagesContainer = null
        messagesScroll = null
        speakingMessageButtons.clear()
        agentIndicator = null
        statusLine = null
        approvalBanner = null
        retryButton = null
        input = null
        sendButton = null
        voiceButton = null
        voiceHint = null
        voiceListeningRow = null
        voiceLevels = null
        confirmPrompt = null
        confirmButtons = null
        try {
            windowManager.removeView(view)
        } catch (error: Exception) {
            Log.w(TAG, "could not remove the bubble window: ${error.javaClass.simpleName}")
        }
    }

    private fun startCollecting() {
        stateJob?.cancel()
        stateJob = scope.launch {
            combine(controller.state, approvals.pending) { state, pending ->
                state to pending
            }.collect { (state, pending) ->
                val previousPhase = chatState.phase
                chatState = state
                approvalUi = BubbleApprovalState.of(state.phase, pending.size)
                // phone-dashboard T7: the panel collapses while the agent works
                // and opens again when the turn has something to read.
                applyTurnPanel(previousPhase, state)
                // G2: the project pick list is useless in the circle, so the
                // panel opens as soon as the flow asks its first question.
                if (state.projectPrompt != null && mode == BubbleMode.COLLAPSED && visible) {
                    expand()
                }
                render()
                handleTurnVoiceOutput(previousPhase, state)
                // T23: an approval that leaves the pending poll was decided by
                // another surface or expired; the voice loop stops without a
                // second notification.
                onPendingApprovals(pending)
            }
        }
        voiceJob?.cancel()
        voiceJob = scope.launch {
            VoiceInputChannel.events.collect { event ->
                when (event) {
                    is VoiceInputEvent.Transcript -> acceptTranscript(event.text)
                    VoiceInputEvent.Failed -> showVoiceFailure()
                }
            }
        }
        permissionJob?.cancel()
        permissionJob = scope.launch {
            MicPermissionChannel.results.collect { granted ->
                dispatchVoice(
                    if (granted) BubbleVoiceEvent.PermissionGranted
                    else BubbleVoiceEvent.PermissionDenied,
                )
            }
        }
        themeJob?.cancel()
        themeJob = scope.launch {
            settings.themeSettings.collect { theme ->
                val next = glassStyleOf(theme)
                if (next == style) return@collect
                style = next
                if (!visible) return@collect
                // A palette change must repaint the live window, not only the
                // next one: the owner can change the theme with the bubble up.
                // The transient suggestion windows are rebuilt on the next cue.
                hideSuggestionWindows()
                cancelIdleAnimation()
                rebuildContent()
            }
        }
        agentSettingsJob?.cancel()
        agentSettingsJob = scope.launch {
            // P3: the shared "<model> · <effort> · <terminal>" line follows the
            // server setting live, including a change made on the desk.
            AppSettingsProvider.getOrNull()?.settings?.collect { shared ->
                val label = shared.compactAgentLabel()
                agentIndicator?.text = label
                agentIndicator?.visibility = if (label.isBlank()) View.GONE else View.VISIBLE
            }
        }
        recordingJob?.cancel()
        recordingJob = scope.launch {
            OfflineVoiceRecorder.isRecording.collect { active ->
                recordingBanner?.visibility = if (active) View.VISIBLE else View.GONE
            }
        }
    }

    private fun rebuildContent() {
        when (mode) {
            BubbleMode.COLLAPSED -> buildPill()
            BubbleMode.EXPANDED -> buildPanel()
        }
        render()
    }

    // --- collapsed circle ------------------------------------------------

    private fun buildPill() {
        val container = root ?: return
        container.removeAllViews()
        val size = BubbleWindowSpecs.forMode(
            BubbleMode.COLLAPSED,
            BASE_FLAGS,
            screenSize().first,
            screenSize().second,
            density,
        ).width

        // The circle is its own view so the idle animation scales the glass and
        // the mark together while the approval badge stays crisp outside it.
        val liquid = BubbleLiquidFill(style, dp(1).toFloat(), liquidPhysics)
        val circle = FrameLayout(service).apply {
            background = liquid
            contentDescription = OPEN_DESCRIPTION
            isClickable = false
            layoutParams = FrameLayout.LayoutParams(size, size)
            installDrag(this)
        }
        val markView = ImageView(service).apply {
            setImageResource(R.drawable.idupi_mark)
            imageTintList = ColorStateList.valueOf(style.markTint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            isClickable = false
            val inset = dp(13)
            layoutParams = FrameLayout.LayoutParams(
                (size - inset * 2).coerceAtLeast(1),
                (size - inset * 2).coerceAtLeast(1),
                Gravity.CENTER,
            )
        }
        circle.addView(markView)

        val badgeView = TextView(service).apply {
            text = "!"
            setTextColor(COLOR_ON_ERROR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(style.badge)
            }
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(20), dp(20)).apply {
                gravity = badgeGravity()
            }
        }
        // T5: a second, smaller badge says "tengo tu sugerencia lista" or how
        // many Navi alerts wait. It sits on the opposite corner from the "!".
        val dotView = TextView(service).apply {
            setTextColor(COLOR_ON_ERROR)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(style.error)
            }
            visibility = View.GONE
            isClickable = false
            contentDescription = "Avisos pendientes en la burbuja"
            layoutParams = FrameLayout.LayoutParams(dp(18), dp(18)).apply {
                gravity = suggestionDotGravity()
                setMargins(0, 0, dp(4), dp(4))
            }
        }
        container.addView(circle)
        container.addView(badgeView)
        container.addView(dotView)
        pill = circle
        pillLiquid = liquid
        mark = markView
        badge = badgeView
        suggestionDot = dotView
        panel = null
        messagesContainer = null
        messagesScroll = null
        speakingMessageButtons.clear()
        agentIndicator = null
        statusLine = null
        approvalBanner = null
        retryButton = null
        input = null
        sendButton = null
        voiceButton = null
        voiceHint = null
        voiceListeningRow = null
        voiceLevels = null
        confirmPrompt = null
        confirmButtons = null
        startIdleAnimation(circle, liquid)
    }

    /**
     * Continuous gentle fluid wave and subtle sinusoidal breathing on the orb.
     * Single `ValueAnimator`, cancelled on detach and on every rebuild.
     */
    private fun startIdleAnimation(circle: View, liquid: BubbleLiquidFill) {
        cancelIdleAnimation()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        var lastTickMs = SystemClock.uptimeMillis()
        var breathRadians = 0f
        idleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = IDLE_BREATH_MILLIS
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = SystemClock.uptimeMillis()
                val dt = ((now - lastTickMs) / 1000f).coerceIn(0f, 0.05f)
                lastTickMs = now
                if (circle.isShown) {
                    breathRadians = (breathRadians + dt * (2f * PI.toFloat() / 4.2f)) % (2f * PI.toFloat())
                    val breath = 0.5f + 0.5f * cos(breathRadians)
                    val scale = IDLE_SCALE_MIN + (1f - IDLE_SCALE_MIN) * breath
                    circle.scaleX = scale
                    circle.scaleY = scale
                    val calmFactor = when {
                        docked -> 0.55f
                        chatState.isBusy -> 1.25f
                        else -> 1f
                    }
                    liquid.advance(dt, calmFactor)
                }
            }
            start()
        }
    }

    private fun cancelIdleAnimation() {
        idleAnimator?.cancel()
        idleAnimator = null
    }

    /** The badge sits on the visible side, so a docked circle still shows it. */
    private fun badgeGravity(): Int {
        if (!docked) return Gravity.TOP or Gravity.END
        val size = pillSize()
        val left = BubbleOverlayPosition.snapsLeft(position.first, size, screenSize().first)
        return Gravity.TOP or (if (left) Gravity.END else Gravity.START)
    }

    /** T5 dot: same visible-side rule, opposite corner from the approval badge. */
    private fun suggestionDotGravity(): Int {
        if (!docked) return Gravity.BOTTOM or Gravity.END
        val size = pillSize()
        val left = BubbleOverlayPosition.snapsLeft(position.first, size, screenSize().first)
        return Gravity.BOTTOM or (if (left) Gravity.END else Gravity.START)
    }

    // --- expanded panel ---------------------------------------------------

    private fun createPanelFrame(page: BubblePage): LinearLayout =
        LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = glassSurface(
                fill = style.panelFill,
                radiusDp = PANEL_CORNER_DP,
                strokeColor = style.panelRim,
            )
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            addView(buildHeader(page))
        }

    private fun buildPanel(animate: Boolean = false) {
        val container = root ?: return
        container.removeAllViews()

        val card = createPanelFrame(BubblePage.CHAT)
        val body = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        card.addView(body)
        body.addView(buildApprovalBanner())
        body.addView(buildRecordingBanner())
        body.addView(buildAgentIndicator())

        val scroll = ScrollView(service).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val messages = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        scroll.addView(messages)
        body.addView(scroll)

        body.addView(buildStatusLine())
        body.addView(buildConfirmPrompt())
        body.addView(buildConfirmButtons())
        body.addView(buildProjectPrompt())
        body.addView(buildRetryButton())
        body.addView(buildInputRow())

        container.addView(card)
        if (animate) animatePageIn(body, BubblePage.CHAT)
        panel = card
        messagesContainer = messages
        messagesScroll = scroll
        pill = null
        pillLiquid = null
        mark = null
        badge = null
    }

    private fun buildHeader(page: BubblePage): View {
        val row = FrameLayout(service)
        val branding = LinearLayout(service).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
        val markView = ImageView(service).apply {
            setImageResource(R.drawable.idupi_mark)
            imageTintList = ColorStateList.valueOf(style.markTint)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply {
                rightMargin = dp(8)
            }
        }
        val title = TextView(service).apply {
            text = "IDUPI"
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        branding.addView(markView)
        branding.addView(title)
        row.addView(branding, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(HEADER_ICON_DP), Gravity.START or Gravity.CENTER_VERTICAL,
        ))
        row.addView(buildPageTabs(page), FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(HEADER_ICON_DP), Gravity.CENTER,
        ))
        val minimize = { if (page == BubblePage.NOTICES) closeNoticesCard() else collapse(animate = true) }
        val actions = LinearLayout(service).apply {
            if (page == BubblePage.CHAT) {
                addView(headerIconButton("+", "Nueva conversación") {
                    startNewConversation()
                })
            }
            addView(headerIconButton("—", "Minimizar", minimize))
            addView(headerIconButton("▤", "Abrir Alertas") {
                minimize()
                openAlerts()
            })
        }
        row.addView(actions, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(HEADER_ICON_DP), Gravity.END or Gravity.CENTER_VERTICAL,
        ))
        installPanelDrag(row, page)
        return row
    }

    /** Compact glass icon button for the panel header (notification-flow T4). */
    private fun headerIconButton(
        glyph: String,
        description: String,
        onClick: () -> Unit,
    ): TextView = TextView(service).apply {
        text = glyph
        contentDescription = description
        setTextColor(style.textPrimary)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        gravity = Gravity.CENTER
        background = glassSurface(
            fill = style.inputFill,
            radiusDp = 14,
            strokeColor = style.glassOutline,
        )
        isClickable = true
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(HEADER_ICON_DP), dp(HEADER_ICON_DP)).apply {
            marginStart = dp(6)
        }
    }

    private fun buildApprovalBanner(): View {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            // Semantic, never themed: the owner must recognise "needs you".
            background = glassSurface(
                fill = BubbleGlassStyle.withAlpha(style.warning, WARNING_FILL_ALPHA),
                radiusDp = 12,
                strokeColor = style.warning,
            )
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val label = TextView(service).apply {
            text = "Esperando tu aprobación"
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val open = filledButton("Ver en Alertas") { openAlerts() }
        row.addView(label)
        row.addView(open)
        return row.also { approvalBanner = it }
    }

    /** Visible only while the offline voice recorder holds the microphone. */
    private fun buildRecordingBanner(): View {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = glassSurface(
                fill = BubbleGlassStyle.withAlpha(style.error, WARNING_FILL_ALPHA),
                radiusDp = 12,
                strokeColor = style.error,
            )
            visibility = if (OfflineVoiceRecorder.isRecording.value) View.VISIBLE else View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }
        val label = TextView(service).apply {
            text = "Grabando audio…"
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val stop = filledButton("Detener") {
            scope.launch {
                val result = withContext(Dispatchers.IO) { OfflineVoiceRecorder.stop(service) }
                Toast.makeText(service, result.message, Toast.LENGTH_SHORT).show()
                controller.showExternalResult(
                    request = "Detener grabación",
                    answer = if (result.ok) result.message else "",
                    failure = if (result.ok) null else result.message,
                )
            }
        }
        row.addView(label)
        row.addView(stop)
        return row.also { recordingBanner = it }
    }

    /**
     * Starts a fresh chat thread while preserving long-term phone memory.
     * Stops any active confirmation loop, dictation, or TTS playback so the
     * new conversation begins cleanly.
     */
    private fun startNewConversation() {
        cancelConfirmLoop()
        stopTts()
        abandonVoice(render = true)
        requestOrigin = BubbleRequestOrigin.TYPED
        dictatedDraft = false
        applyingTranscript = true
        try {
            input?.setText("")
        } finally {
            applyingTranscript = false
        }
        controller.startNewConversation()
        Toast.makeText(service, "Nueva conversación iniciada", Toast.LENGTH_SHORT).show()
    }

    /**
     * Sends the owner to Alertas, where the approvals card owns the decision.
     * The bubble never approves or rejects: that is the whole point of the
     * queue living on the phone.
     */
    private fun openAlerts() {
        val intent = Intent(service, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            )
            putExtra(InboxNotifier.EXTRA_OPEN_ALERTS, true)
        }
        try {
            service.startActivity(intent)
        } catch (error: Exception) {
            Log.w(TAG, "could not open Alertas: ${error.javaClass.simpleName}")
        }
    }

    /**
     * The compact pick list of the G2 project flow: one question, one-tap
     * answers, plus "Volver a detectar" when no agent is available. Voice
     * answers ("el segundo", a project name, "en el PC") go through the same
     * controller and need no buttons.
     */
    private fun buildProjectPrompt(): View =
        LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, dp(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }.also { projectPromptRow = it }

    private fun renderProjectPrompt() {
        val row = projectPromptRow ?: return
        row.removeAllViews()
        val prompt = chatState.projectPrompt
        if (prompt == null) {
            row.visibility = View.GONE
            return
        }
        row.visibility = View.VISIBLE

        row.addView(TextView(service).apply {
            text = prompt.title
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
        })
        if (prompt.hint.isNotBlank()) {
            row.addView(TextView(service).apply {
                text = prompt.hint
                setTextColor(if (prompt.options.isEmpty()) style.error else style.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding(0, dp(2), 0, dp(4))
            })
        }
        prompt.options.forEachIndexed { index, label ->
            row.addView(projectOptionButton(label, enabled = !prompt.busy) {
                onProjectOption(index)
            })
        }
        if (prompt.allowRedetect) {
            row.addView(projectOptionButton("Volver a detectar", enabled = !prompt.busy, filled = true) {
                controller.redetectProjectAgents()
            })
        }
        row.addView(projectOptionButton("Cancelar", enabled = !prompt.busy) {
            controller.cancelProjectFlow()
        })
    }

    private fun projectOptionButton(
        label: String,
        enabled: Boolean,
        filled: Boolean = false,
        onClick: () -> Unit,
    ): Button {
        val button = if (filled) filledButton(label, onClick) else glassButton(label, onClick)
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else 0.5f
        button.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(4) }
        return button
    }

    private fun onProjectOption(index: Int) {
        when (chatState.projectPrompt?.step) {
            ProjectOpenStep.PROJECT -> controller.chooseProject(index)
            ProjectOpenStep.AGENT -> controller.chooseAgent(index)
            ProjectOpenStep.TARGET -> controller.chooseTarget(index)
            null -> Unit
        }
    }

    private fun buildStatusLine(): View =
        TextView(service).apply {
            setTextColor(style.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(4), 0, dp(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }.also { statusLine = it }

    /**
     * P3 compact indicator: "<model> · <effort> · <terminal>" right under the
     * panel header. Small and single-line; hidden until a settings body exists.
     */
    private fun buildAgentIndicator(): View =
        TextView(service).apply {
            setTextColor(style.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, dp(2))
            text = currentAgentLabel()
            visibility = if (text.isBlank()) View.GONE else View.VISIBLE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }.also { agentIndicator = it }

    private fun currentAgentLabel(): String =
        AppSettingsProvider.getOrNull()?.settings?.value?.compactAgentLabel().orEmpty()

    /**
     * The read-back line of the spoken loop (T21/T23): the same sentence
     * TextToSpeech speaks, so the owner both hears and reads what the bubble is
     * asking before she answers.
     */
    private fun buildConfirmPrompt(): View =
        TextView(service).apply {
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, dp(6), 0, dp(2))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }.also {
            confirmPrompt = it
            renderConfirmPrompt()
        }

    /**
     * Aprobar / Rechazar under the prompt (T4): owners who type instead of
     * speak decide through the same path as a voice answer. Hidden unless a
     * bubble approval owns the loop.
     */
    private fun buildConfirmButtons(): View {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            visibility = View.GONE
            setPadding(0, dp(2), 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        row.addView(filledButton("Aprobar") { onApprovalButton(approve = true) }
            .apply { layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { rightMargin = dp(8) } })
        row.addView(glassButton("Rechazar") { onApprovalButton(approve = false) })
        return row.also { confirmButtons = it }
    }

    private fun buildRetryButton(): View =
        filledButton("Reintentar") { controller.retry() }.apply {
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        }.also { retryButton = it }

    private fun buildInputRow(): View {
        val column = LinearLayout(service).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        val field = EditText(service).apply {
            hint = "¿Qué necesitas?"
            setHintTextColor(style.textSecondary)
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 3
            setPadding(dp(10), dp(8), dp(10), dp(8))
            background = glassSurface(
                fill = style.inputFill,
                radiusDp = 12,
                strokeColor = style.glassOutline,
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEND) {
                    sendDraft()
                    true
                } else {
                    false
                }
            }
            // The owner can tap the field to restore keyboard focus. Returning false lets the
            // EditText process the same gesture normally.
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                    handleFocusEvent(BubbleFocusEvent.FIELD_TAPPED)
                }
                false
            }
            // T17: dictation tracks its own drafts. The overlay's writes are
            // flagged, so only a real edit by the owner turns the draft typed.
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(
                    s: CharSequence?,
                    start: Int,
                    count: Int,
                    after: Int,
                ) = Unit

                override fun onTextChanged(
                    s: CharSequence?,
                    start: Int,
                    before: Int,
                    count: Int,
                ) = Unit

                override fun afterTextChanged(s: Editable?) {
                    if (applyingTranscript) return
                    dictatedDraft = false
                    // T21/T23: typing while the spoken loop runs is the owner
                    // taking over; the loop stops and a pending approval falls
                    // back to its notification, never to a silent dead end.
                    if (confirmState != BubbleConfirmState.Idle) {
                        dispatchConfirm(BubbleConfirmEvent.UserTyped)
                    }
                }
            })
        }
        val send = filledButton("Enviar") { sendDraft() }
        // T11: the primary path is in-bubble dictation; the recognizer sheet is
        // reached only through the reducer's fallback.
        val dictate = glassButton("Dictar") { onMicTapped() }
        val hideKeyboard = glassButton(HIDE_KEYBOARD_GLYPH) {
            handleFocusEvent(BubbleFocusEvent.HIDE_KEYBOARD)
        }.apply {
            contentDescription = BubbleFocusReducer.HIDE_KEYBOARD_DESCRIPTION
        }
        val buttons = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            addView(send)
            addView(
                dictate,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { leftMargin = dp(8) },
            )
            addView(
                hideKeyboard,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { leftMargin = dp(8) },
            )
        }
        val hint = TextView(service).apply {
            setTextColor(style.error)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, dp(6), 0, 0)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        column.addView(field)
        column.addView(buildVoiceListeningRow())
        column.addView(buttons)
        column.addView(hint)
        input = field
        sendButton = send
        voiceButton = dictate
        voiceHint = hint
        return column
    }

    /**
     * The listening feedback that lives inside the panel (T11): the dancing
     * level bars and "Escuchando…". The partial transcript goes into the field
     * itself, not here, so the owner can already edit it while speaking.
     */
    private fun buildVoiceListeningRow(): View {
        val row = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(6) }
        }
        val bars = VoiceLevelView(service, barColor = style.primary).apply {
            layoutParams = LinearLayout.LayoutParams(dp(64), dp(18))
        }
        val label = TextView(service).apply {
            text = BubbleVoiceReducer.MESSAGE_LISTENING
            setTextColor(style.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), 0, 0, 0)
        }
        row.addView(bars)
        row.addView(label)
        voiceLevels = bars
        voiceListeningRow = row
        return row
    }

    // --- dictation (T5, in-bubble since T11) ------------------------------

    /**
     * The mic toggle. The reducer decides everything: ask for RECORD_AUDIO,
     * start or finish the recognizer, retry after an error, or fall back to the
     * system sheet when the phone cannot dictate in-process.
     *
     * T21/T23: while the spoken loop runs the microphone belongs to it, so a
     * mic tap stops the loop (and a pending approval falls back to its
     * notification); a second tap starts a fresh dictation.
     */
    private fun onMicTapped() {
        stopTts()
        if (OfflineVoiceRecorder.isRecording.value) {
            Toast.makeText(service, "Detén la grabación de audio antes de dictar.", Toast.LENGTH_SHORT).show()
            return
        }
        if (confirmState != BubbleConfirmState.Idle) {
            cancelConfirmLoop()
            return
        }
        dispatchVoice(
            BubbleVoiceEvent.MicTapped(
                permissionGranted = MicPermission.isGranted(service),
                recognizerAvailable = inBubbleRecognitionAvailable(),
            ),
        )
    }

    private fun inBubbleRecognitionAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(service) ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                SpeechRecognizer.isOnDeviceRecognitionAvailable(service))

    private fun dispatchVoice(event: BubbleVoiceEvent) {
        val decision = BubbleVoiceReducer.reduce(voiceState, event)
        voiceState = decision.state
        decision.actions.forEach(::applyVoiceAction)
        renderVoice()
    }

    private fun applyVoiceAction(action: BubbleVoiceAction) {
        when (action) {
            BubbleVoiceAction.RequestMicrophonePermission -> startMicPermission()
            BubbleVoiceAction.StartRecognizer -> startSpeech()
            BubbleVoiceAction.StopRecognizer -> stopSpeech()
            BubbleVoiceAction.LaunchSystemDictation -> launchDictation()
            is BubbleVoiceAction.PutText -> putTranscript(action.text)
        }
    }

    /**
     * The overlay cannot request a runtime permission, so a transparent
     * activity asks once and publishes its answer on [MicPermissionChannel].
     */
    private fun startMicPermission() {
        val intent = Intent(service, MicPermissionActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        try {
            service.startActivity(intent)
        } catch (error: Exception) {
            Log.w(TAG, "could not ask for the microphone: ${error.javaClass.simpleName}")
            // No dialog means no permission: the system sheet still works.
            dispatchVoice(BubbleVoiceEvent.PermissionDenied)
        }
    }

    /**
     * Starts the in-bubble recognizer for one listening attempt.
     *
     * [intent] defaults to the T5/T11 request; the T22 retry passes the intent
     * of the failed attempt so the owner keeps the same language and extras.
     *
     * @return true when a recognizer is listening when this returns, including
     *   a successful T22 retry with the standard recognizer.
     */
    private fun startSpeech(intent: Intent = recognitionIntent()): Boolean {
        speechIntent = intent
        return try {
            stopRequested = false
            ensureSpeechRecognizer().startListening(intent)
            true
        } catch (error: Exception) {
            Log.w(
                TAG,
                "could not start in-bubble dictation (onDevice=$speechOnDevice): " +
                    error.javaClass.simpleName,
            )
            onStartSpeechFailure()
        }
    }

    /**
     * Applies the start-failure half of the T22 table: an on-device start that
     * throws retries the standard recognizer; a standard one that throws leaves
     * the system sheet as the only dictation left on this phone.
     *
     * @return true when the retry is listening.
     */
    private fun onStartSpeechFailure(): Boolean =
        when (BubbleRecognizerRecovery.forStartFailure(speechOnDevice)) {
            RecognizerRecovery.RETRY_STANDARD -> retryWithStandardRecognizer()
            RecognizerRecovery.SYSTEM_SHEET -> {
                fallBackToSystemSheet()
                false
            }
            RecognizerRecovery.REPORT -> {
                showVoiceFailure()
                false
            }
        }

    /**
     * T22: the on-device model cannot serve this phone. Destroy it, keep it
     * disabled for the rest of the overlay's life and listen again with the
     * standard recognizer without touching the state: the owner keeps the same
     * "Escuchando…" UI, sees no error and the spoken loop keeps waiting for its
     * answer. A failure of this standard attempt is evaluated as a standard
     * one, so the retry can never repeat.
     *
     * @return true when the standard recognizer started listening.
     */
    private fun retryWithStandardRecognizer(): Boolean {
        onDeviceRecognizerDisabled = true
        destroySpeechRecognizer()
        return startSpeech(recognitionIntent())
    }

    /**
     * T22: in-process dictation cannot answer here, so the existing system
     * sheet takes over (the path that has worked since 1.55). Inside the spoken
     * approval loop the sheet never opens: the loop stops like on any other
     * failure and the approval falls back to its notification.
     */
    private fun fallBackToSystemSheet() {
        destroySpeechRecognizer()
        if (confirmState != BubbleConfirmState.Idle) {
            stopLoopOnFailure()
            return
        }
        voiceState = BubbleVoiceState.Idle
        renderVoice()
        launchDictation()
    }

    /** Ends the spoken loop on a failure; a pending approval falls back. */
    private fun stopLoopOnFailure() {
        voiceState = BubbleVoiceState.Idle
        renderVoice()
        dispatchConfirm(BubbleConfirmEvent.NoSpeech)
    }

    /**
     * One recognizer for the life of the listening attempts; T11 prefers the
     * on-device model on API 31+ because it answers without a round trip.
     *
     * T22 drops that preference for the rest of the overlay's life after the
     * first on-device failure ([onDeviceRecognizerDisabled]): such a failure
     * usually means the on-device model has no model for the owner's Spanish
     * locale, so a retried attempt uses the standard recognizer the phone is
     * known to accept. Until then this is the T11 behaviour unchanged.
     */
    private fun ensureSpeechRecognizer(): SpeechRecognizer {
        speech?.let { return it }
        val onDevice = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !onDeviceRecognizerDisabled &&
            SpeechRecognizer.isOnDeviceRecognitionAvailable(service)
        val created = if (onDevice) {
            SpeechRecognizer.createOnDeviceSpeechRecognizer(service)
        } else {
            SpeechRecognizer.createSpeechRecognizer(service)
        }
        created.setRecognitionListener(recognitionListener)
        speech = created
        speechOnDevice = onDevice
        if (onDevice && !onDeviceSupportChecked && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            onDeviceSupportChecked = true
            probeInstalledSpeechLanguages()
        }
        return created
    }

    private fun probeInstalledSpeechLanguages() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val probe = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(service) }.getOrNull()
            ?: return
        val probeIntent = recognitionIntent()
        val started = runCatching {
            probe.checkRecognitionSupport(
                probeIntent,
                service.mainExecutor,
                object : RecognitionSupportCallback {
                    override fun onSupportResult(recognitionSupport: RecognitionSupport) {
                        try {
                            val installed = recognitionSupport.installedOnDeviceLanguages
                            if (installed.isNotEmpty()) {
                                installedOnDeviceLanguages = installed
                            }
                            val hasSpanishInstalled = installed.any { it.startsWith("es", ignoreCase = true) }
                            if (!hasSpanishInstalled) {
                                val supported = recognitionSupport.supportedOnDeviceLanguages
                                val candidate = VoiceInputContract.resolveOnDeviceLanguage(
                                    Locale.getDefault().toLanguageTag(),
                                    supported,
                                )
                                if (supported.any { it.equals(candidate, ignoreCase = true) }) {
                                    val downloadIntent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, candidate)
                                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, candidate)
                                    }
                                    runCatching { probe.triggerModelDownload(downloadIntent) }
                                }
                            }
                        } finally {
                            runCatching { probe.destroy() }
                        }
                    }

                    override fun onError(error: Int) {
                        runCatching { probe.destroy() }
                    }
                },
            )
            true
        }.getOrDefault(false)
        if (!started) runCatching { probe.destroy() }
    }

    /** SODA-compatible Spanish (`es-US` / installed `es-*`) so offline dictation works without error 12. */
    private fun recognitionIntent(): Intent {
        val language = VoiceInputContract.resolveOnDeviceLanguage(
            Locale.getDefault().toLanguageTag(),
            installedOnDeviceLanguages,
        )
        return Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
    }

    /**
     * Asks the recognizer to finish instead of dropping the attempt: the final
     * transcript still arrives in `onResults`, which is what the owner expects
     * from tapping the mic a second time.
     */
    private fun stopSpeech() {
        // A failure after Detener must not restart the microphone (T22).
        stopRequested = true
        try {
            speech?.stopListening()
        } catch (error: Exception) {
            Log.w(TAG, "could not stop dictation: ${error.javaClass.simpleName}")
        }
    }

    /** Cancels and destroys the live recognizer, if any (T11, retry in T22). */
    private fun destroySpeechRecognizer() {
        val recognizer = speech ?: return
        speech = null
        speechOnDevice = false
        try {
            recognizer.cancel()
            recognizer.destroy()
        } catch (error: Exception) {
            Log.w(TAG, "could not destroy dictation: ${error.javaClass.simpleName}")
        }
    }

    /**
     * Cancels and destroys the recognizer (T11: on collapse, detach and send).
     * The next mic tap creates a fresh one.
     */
    private fun abandonVoice(render: Boolean) {
        destroySpeechRecognizer()
        voiceState = BubbleVoiceState.Idle
        stopRequested = false
        if (render) renderVoice()
    }

    /**
     * Fallback only: the existing transparent activity opens the system
     * recognizer sheet when RECORD_AUDIO is denied or no recognizer exists.
     */
    private fun launchDictation() {
        val intent = Intent(service, VoiceInputActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NO_HISTORY or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
            )
        }
        try {
            service.startActivity(intent)
        } catch (error: Exception) {
            Log.w(TAG, "could not open dictation: ${error.javaClass.simpleName}")
            showVoiceFailure()
        }
    }

    /**
     * A system-sheet transcript lands in the field for editing and keeps the
     * T5 rule: the sheet path never enters the voice confirmation loop.
     */
    private fun acceptTranscript(text: String) {
        voiceState = BubbleVoiceState.Idle
        putTranscript(text)
        renderVoice()
    }

    /**
     * The only writer of the field for dictation: partial hypotheses stream in
     * and the final transcript stays for editing. Since T23 the overlay sends
     * a final transcript straight to the agent through the send button's path
     * (no read-back); partials keep the T11 rule and never send. This never
     * asks for field focus: starting to listen must not force the IME up (T16).
     */
    private fun putTranscript(text: String) {
        val field = input ?: return
        applyingTranscript = true
        field.setText(text)
        field.setSelection(text.length)
        applyingTranscript = false
        // T17: this draft is a transcript until the owner edits it.
        dictatedDraft = true
        voiceHint?.visibility = View.GONE
    }

    private fun showVoiceFailure() {
        voiceState = BubbleVoiceState.Error(VoiceInputContract.FAILURE_MESSAGE)
        renderVoice()
    }

    /** Paints the mic toggle, the level bars and the short error copy. */
    private fun renderVoice() {
        val listening = voiceState as? BubbleVoiceState.Listening
        voiceListeningRow?.visibility = if (listening != null) View.VISIBLE else View.GONE
        listening?.let { voiceLevels?.setLevel(it.level) }
        voiceLevels?.setActive(listening != null)

        voiceButton?.text = if (listening != null) "Detener" else "Dictar"
        voiceButton?.contentDescription =
            if (listening != null) "Detener el dictado" else "Dictar tu pedido"
        val waitingForPermission = voiceState == BubbleVoiceState.RequestingPermission
        voiceButton?.isEnabled = !waitingForPermission
        voiceButton?.alpha = if (waitingForPermission) 0.5f else 1f

        when (val state = voiceState) {
            is BubbleVoiceState.Error -> {
                voiceHint?.text = state.message
                voiceHint?.visibility = View.VISIBLE
            }
            else -> voiceHint?.visibility = View.GONE
        }
    }

    /**
     * Thin bridge: every recognizer callback becomes one reducer event.
     *
     * `onError` first applies the T22 recovery table: an on-device failure
     * retries the standard recognizer without leaving the Listening UI (the
     * spoken loop keeps waiting), while a standard failure either keeps T11's
     * copy or opens the system sheet when in-process dictation is unusable.
     */
    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) {
            dispatchVoice(BubbleVoiceEvent.Level(rmsdB))
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onError(error: Int) {
            val onDevice = speechOnDevice
            val recovery = BubbleRecognizerRecovery.forError(
                onDevice = onDevice,
                errorCode = error,
            )
            // No transcript here on purpose: ids and codes only (T22).
            Log.w(
                TAG,
                "recognizer error code=$error onDevice=$onDevice recovery=$recovery",
            )
            // A callback from a recognizer already destroyed (collapse, send,
            // detach, or the on-device instance the T22 retry dropped) owns
            // nothing and must never open the sheet by itself.
            if (speech == null) return
            if (recovery == RecognizerRecovery.RETRY_STANDARD && !stopRequested) {
                // T22: same Listening UI, standard recognizer; inside the
                // spoken loop it simply keeps waiting for its answer.
                retryWithStandardRecognizer()
                return
            }
            if (confirmState != BubbleConfirmState.Idle) {
                // Inside the spoken approval loop any final failure ends the
                // conversation and falls back to the notification. A
                // SYSTEM_SHEET verdict never opens the sheet from here.
                stopLoopOnFailure()
                return
            }
            if (recovery == RecognizerRecovery.SYSTEM_SHEET && !stopRequested) {
                fallBackToSystemSheet()
                return
            }
            dispatchVoice(recognitionErrorEvent(error))
        }
        override fun onResults(results: Bundle?) {
            val text = firstResult(results)
            if (confirmState != BubbleConfirmState.Idle) {
                // The approval loop is listening: this transcript is the
                // answer, not a new request, so it never reaches the field.
                voiceState = BubbleVoiceState.Idle
                renderVoice()
                val approval = voiceApproval
                when {
                    approval != null &&
                        ApprovalVoiceRouting.isExpired(approval, System.currentTimeMillis()) ->
                        dispatchConfirm(BubbleConfirmEvent.Expired)
                    text != null -> dispatchConfirm(BubbleConfirmEvent.Answer(text))
                    else -> dispatchConfirm(BubbleConfirmEvent.NoSpeech)
                }
                return
            }
            if (text != null) {
                // T11 places the transcript in the field; T23 sends it straight
                // to the agent through the send button's path (no read-back).
                dispatchVoice(BubbleVoiceEvent.Final(text))
                dispatchConfirm(BubbleConfirmEvent.FinalTranscript(text))
            } else {
                dispatchVoice(BubbleVoiceEvent.NoSpeech)
            }
        }
        override fun onPartialResults(partialResults: Bundle?) {
            // While the loop listens a partial is the answer in progress; it
            // must never overwrite the request the bubble is confirming.
            if (confirmState != BubbleConfirmState.Idle) return
            val text = firstResult(partialResults) ?: return
            dispatchVoice(BubbleVoiceEvent.Partial(text))
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun recognitionErrorEvent(error: Int): BubbleVoiceEvent = when (error) {
        SpeechRecognizer.ERROR_NO_MATCH,
        SpeechRecognizer.ERROR_SPEECH_TIMEOUT,
        -> BubbleVoiceEvent.NoSpeech
        SpeechRecognizer.ERROR_NETWORK,
        SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
        -> BubbleVoiceEvent.NetworkError
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> BubbleVoiceEvent.Busy
        else -> BubbleVoiceEvent.OtherError
    }

    private fun firstResult(results: Bundle?): String? =
        results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }

    // --- voice confirmation loop (T21, approval loop since T23) -----------

    /**
     * Runs the pure loop reducer and applies its actions on the main thread.
     *
     * The loop only exists for a voice approval now (T23): the request path
     * sends a dictated final transcript straight to the agent. The recognizer
     * is shared with T11: while the loop is active it "owns" the microphone,
     * and leaving the loop drops the recognizer so a late transcript can never
     * approve, reject or overwrite anything.
     */
    private fun dispatchConfirm(event: BubbleConfirmEvent) {
        val wasActive = confirmState != BubbleConfirmState.Idle
        val decision = if (voiceApproval != null) {
            BubbleVoiceApprovalReducer.reduce(confirmState, event, voiceApprovalKind)
        } else {
            BubbleVoiceConfirmReducer.reduce(confirmState, event)
        }
        confirmState = decision.state
        if (wasActive && confirmState == BubbleConfirmState.Idle) {
            abandonVoice(render = true)
        }
        decision.actions.forEach(::applyConfirmAction)
        renderConfirmPrompt()
    }

    private fun applyConfirmAction(action: BubbleConfirmAction) {
        when (action) {
            is BubbleConfirmAction.ShowPrompt -> {
                confirmPromptText = action.text
                renderConfirmPrompt()
            }
            is BubbleConfirmAction.Speak -> speakPrompt(action.text)
            BubbleConfirmAction.StartRecognizer -> startConfirmListening()
            BubbleConfirmAction.Send -> sendWhenIdle()
            BubbleConfirmAction.HidePrompt -> {
                confirmPromptText = null
                renderConfirmPrompt()
            }
            BubbleConfirmAction.StopTts -> stopTts()
            BubbleConfirmAction.Approve -> decideVoiceApproval(approve = true)
            BubbleConfirmAction.Reject -> decideVoiceApproval(approve = false)
            BubbleConfirmAction.ReadScreen -> readVoiceApprovalScreen()
            is BubbleConfirmAction.AppendToCompose -> appendVoiceApprovalText(action.text)
            BubbleConfirmAction.PostFallbackNotification -> stopVoiceApprovalFallback()
        }
    }

    /** Stops the loop from outside an event (collapse, mic tap, teardown). */
    private fun cancelConfirmLoop() {
        if (confirmState == BubbleConfirmState.Idle) return
        dispatchConfirm(BubbleConfirmEvent.Cancelled)
    }

    /**
     * The dictated send path. While another turn is still running the
     * controller would ignore the request, so the text stays in the field
     * instead of being cleared.
     */
    private fun sendWhenIdle() {
        if (chatState.isBusy) {
            confirmPromptText = null
            renderConfirmPrompt()
            return
        }
        sendDraft()
    }

    private fun renderConfirmPrompt() {
        val line = confirmPrompt ?: return
        val text = confirmPromptText
        line.text = text.orEmpty()
        line.visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
        confirmButtons?.visibility =
            if (!text.isNullOrEmpty() && voiceApproval != null) View.VISIBLE else View.GONE
    }

    // --- voice approval of the outbound message (T23) ---------------------

    /**
     * Called by the approval poll (IO thread). The routing rule already said
     * this approval may be voiced; the window work is posted to the main thread
     * and the overlay re-validates before it claims the id. Returning true means
     * the bubble owns the approval and will either voice it or post the
     * fallback notification itself.
     */
    private fun offerVoiceApproval(approval: PhoneApproval): Boolean {
        if (!visible) return false
        scope.launch(Dispatchers.Main) { startVoiceApproval(approval) }
        return true
    }

    /**
     * Starts the spoken approval: expand (undocked, no keyboard), keep the app
     * behind as the accessibility target, speak the question and listen.
     *
     * Bails out to the normal notification when the bubble cannot take it now
     * (another loop or a dictation owns the mic, the routing rule changed) so a
     * claimed approval is never dropped.
     */
    private fun startVoiceApproval(approval: PhoneApproval) {
        val turnId = approval.ownerTurnId
        val ownerTurnActive = OwnerTurnRegistry.hasActiveTurn() &&
            (turnId.isNullOrBlank() || OwnerTurnRegistry.isActive(turnId))
        val route = ApprovalVoiceRouting.decide(
            approval = approval,
            ownerTurnActive = ownerTurnActive,
            bubbleAttached = visible && root != null,
            nowMillis = System.currentTimeMillis(),
        )
        if (route != ApprovalVoiceRoute.Voice ||
            voiceApproval != null ||
            confirmState != BubbleConfirmState.Idle ||
            voiceState is BubbleVoiceState.Listening ||
            voiceState == BubbleVoiceState.RequestingPermission ||
            OfflineVoiceRecorder.isRecording.value
        ) {
            Log.i(TAG, "voice approval skipped: ${approval.id}")
            postApprovalNotification(approval, stillPending = true)
            return
        }
        val kind = ApprovalVoiceRouting.voiceKind(approval)
        if (kind == null) {
            Log.i(TAG, "voice approval skipped: ${approval.id}")
            postApprovalNotification(approval, stillPending = true)
            return
        }
        stopTts()
        voiceApproval = approval
        voiceApprovalKind = kind
        // The same poll already replaced the pending list before offering new
        // rows, so this is the freshest local evidence that the approval is
        // still pending; a later poll without it means it was decided or
        // expired elsewhere.
        voiceApprovalSeenPending = approvals.pending.value.any { it.id == approval.id }
        Log.i(TAG, "voice approval started: ${approval.id}")
        if (mode == BubbleMode.COLLAPSED) expand()
        // The app behind must keep the input focus and stay the accessibility
        // active window; the panel is only a mirror of the spoken question.
        releaseFocusForVoiceApproval()
        // T23 names the messaging app from the command/window; T4/T6 name the
        // Settings app or the selected screen item from the title the owner is
        // looking at (one read for both the app and the generic subject). A
        // T4b plan names its own steps instead of the Settings screen.
        val planText = if (kind == ApprovalVoiceKind.PLAN) {
            ShellPlanText.actionLine(approval.command.args, appLabels)
        } else {
            null
        }
        val planDestructive = kind == ApprovalVoiceKind.PLAN &&
            ApprovalVoiceRouting.planContainsDestructive(approval)
        val screenTitle = if (kind == ApprovalVoiceKind.MESSAGE || kind == ApprovalVoiceKind.PLAN) {
            null
        } else {
            resolveSettingsTitle()
        }
        val appLabel = if (kind == ApprovalVoiceKind.MESSAGE) {
            resolveAppLabel(approval)
        } else {
            screenTitle
        }
        val subject = when (kind) {
            ApprovalVoiceKind.DESTRUCTIVE -> screenTitle
            ApprovalVoiceKind.PLAN -> planText
            else -> null
        }
        val action = when (kind) {
            ApprovalVoiceKind.DESTRUCTIVE -> ApprovalVoiceRouting.destructiveAction(approval)
            ApprovalVoiceKind.PLAN ->
                if (planDestructive) ApprovalVoiceCopy.PLAN_DESTRUCTIVE_FLAG else null
            else -> null
        }
        dispatchConfirm(
            BubbleConfirmEvent.StartApproval(
                ApprovalVoiceCopy.promptFor(kind, appLabel, subject = subject, action = action),
            ),
        )
    }

    /** Settings screen title read for a cache/uninstall prompt, or null. */
    private fun resolveSettingsTitle(): String? = runCatching {
        screenReader.read().recipient?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun releaseFocusForVoiceApproval() {
        hideKeyboard()
        input?.clearFocus()
        if (mode != BubbleMode.EXPANDED || !focusState.windowFocusable) return
        focusState = focusState.copy(imeVisible = false, windowFocusable = false)
        setWindowFocusable(false)
    }

    /**
     * Friendly label of the app that will send, or null so the copy says
     * "esta app". The command's own resource id is the most reliable source
     * (`com.whatsapp:id/send` -> WhatsApp); the live active window comes next.
     * The approval's stored `foregroundApp` is last: on the owner's phone it
     * was a stale "Inicio de One UI" while WhatsApp was on screen.
     */
    private fun resolveAppLabel(approval: PhoneApproval): String? {
        val fromCommand = (approval.command.args["id"] as? JsonPrimitive)?.contentOrNull
            ?.let(ApprovalVoiceCopy::packageFromResourceId)
        val fromWindow = runCatching {
            service.windows
                .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
                .firstOrNull { it.isActive }
                ?.root?.packageName?.toString()
        }.getOrNull()
            ?: runCatching { service.rootInActiveWindow?.packageName?.toString() }.getOrNull()
        listOf(fromCommand, fromWindow)
            .filter { !it.isNullOrBlank() && it != service.packageName }
            .forEach { packageName -> appLabelOf(packageName!!)?.let { return it } }
        return approval.foregroundApp?.label?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun appLabelOf(packageName: String): String? = runCatching {
        val manager = service.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    }.getOrNull()?.takeIf { it.isNotBlank() }

    /**
     * Decides the one approval the loop owns, through the same
     * [PhoneApprovals.decisionFlow] the notification's Aprobar / Rechazar use:
     * the ledger grant and the server decision are identical, so the executor
     * proceeds exactly as it does after a manual approval.
     */
    private fun decideVoiceApproval(approve: Boolean) {
        val approval = voiceApproval ?: return
        voiceApproval = null
        voiceApprovalKind = ApprovalVoiceKind.MESSAGE
        voiceApprovalSeenPending = false
        Log.i(TAG, "voice approval ${approval.id}: ${if (approve) "approved" else "rejected"}")
        scope.launch(Dispatchers.IO) {
            try {
                PhoneApprovals.decisionFlow(service).decide(approval, approve)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // The PC is unreachable: keep the surface the owner knows so
                // she can retry, exactly like the notification receiver does.
                Log.w(TAG, "voice approval ${approval.id} failed: ${error.javaClass.simpleName}")
                postApprovalNotification(approval, stillPending = true)
            }
        }
    }

    private fun readVoiceApprovalScreen() {
        // Screen text is data only: it is spoken, never classified or logged.
        val content = screenReader.read()
        postConfirm(
            BubbleConfirmEvent.ReadDone(content.recipient, content.text, content.detail),
        )
    }

    /**
     * Aprobar / Rechazar (T4): stops the microphone and the spoken prompt, then
     * uses the same reducer decision as the spoken answer ("sí" / "no").
     */
    private fun onApprovalButton(approve: Boolean) {
        if (voiceApproval == null) return
        stopTts()
        abandonVoice(render = true)
        dispatchConfirm(
            if (approve) BubbleConfirmEvent.ButtonApprove else BubbleConfirmEvent.ButtonReject,
        )
    }

    private fun appendVoiceApprovalText(text: String) {
        val appended = screenReader.append(text)
        postConfirm(
            if (appended) BubbleConfirmEvent.AppendDone else BubbleConfirmEvent.AppendFailed,
        )
    }

    /**
     * Runs the next reducer event after the current action list, so the
     * synchronous accessibility read/set-text never re-enters the dispatcher.
     */
    private fun postConfirm(event: BubbleConfirmEvent) {
        scope.launch(Dispatchers.Main) { dispatchConfirm(event) }
    }

    /** The loop ended without an answer: leave the usual notification behind. */
    private fun stopVoiceApprovalFallback() {
        val approval = voiceApproval ?: return
        val stillPending = !voiceApprovalSeenPending ||
            approvals.pending.value.any { it.id == approval.id }
        voiceApproval = null
        voiceApprovalKind = ApprovalVoiceKind.MESSAGE
        voiceApprovalSeenPending = false
        postApprovalNotification(approval, stillPending)
    }

    private fun postApprovalNotification(approval: PhoneApproval, stillPending: Boolean) {
        if (!ApprovalVoiceFallback.shouldNotify(approval, stillPending, System.currentTimeMillis())) {
            return
        }
        Log.i(TAG, "voice approval ${approval.id}: notification fallback")
        approvalNotifier.show(approval)
    }

    /**
     * A poll without the routed approval means another surface decided it or it
     * expired. Only a previously seen row can disappear; the first poll may
     * simply race the routing.
     */
    private fun onPendingApprovals(pending: List<PhoneApproval>) {
        val approval = voiceApproval ?: return
        if (pending.any { it.id == approval.id }) {
            voiceApprovalSeenPending = true
            return
        }
        if (!voiceApprovalSeenPending) return
        val expired = ApprovalVoiceRouting.isExpired(approval, System.currentTimeMillis())
        dispatchConfirm(
            if (expired) BubbleConfirmEvent.Expired else BubbleConfirmEvent.DecidedElsewhere,
        )
        // Neither event leaves a surface behind: the approval is already gone.
        if (confirmState == BubbleConfirmState.Idle) {
            voiceApproval = null
            voiceApprovalKind = ApprovalVoiceKind.MESSAGE
            voiceApprovalSeenPending = false
        }
    }

    /**
     * Starts the recognizer for one loop answer. The T11 listening UI is reused
     * (bars and "Escuchando…") so the owner sees the microphone is hers.
     */
    private fun startConfirmListening() {
        voiceState = BubbleVoiceState.Listening()
        renderVoice()
        if (!startSpeech()) dispatchConfirm(BubbleConfirmEvent.NoSpeech)
    }

    /**
     * Speaks a prompt of the spoken confirmation/approval loop (T21/T23) using
     * assistant audio attributes and transient ducking focus. Initialization is
     * asynchronous; any failure falls back immediately so the loop keeps moving.
     */
    private fun speakPrompt(text: String) {
        speakingMessageIndex = null
        pendingFollowUpAfterTts = false
        updateSpeakerButtons()
        ttsMode = BubbleTtsMode.CONFIRM
        if (ttsFailed) {
            ttsMode = BubbleTtsMode.IDLE
            dispatchConfirm(BubbleConfirmEvent.TtsUnavailable)
            return
        }
        val engine = tts
        if (engine != null && ttsReady) {
            speakNow(engine, text, BubbleTtsMode.CONFIRM)
            return
        }
        pendingSpeech = text
        if (engine == null) {
            tts = TextToSpeech(service) { status -> onTtsInitialized(status) }
                .also(::installTtsListener)
        }
    }

    /**
     * Speaks an assistant answer aloud (auto-spoken after dictated requests or
     * triggered manually via the message's speaker button). Never collides with
     * an active spoken approval loop.
     */
    private fun speakAnswer(
        text: String,
        messageIndex: Int,
        followUpAfterTts: Boolean,
    ) {
        if (confirmState != BubbleConfirmState.Idle || voiceApproval != null) return
        ttsMode = BubbleTtsMode.ANSWER
        speakingMessageIndex = messageIndex
        pendingFollowUpAfterTts = followUpAfterTts
        updateSpeakerButtons()
        if (ttsFailed) {
            onAnswerSpeechFinished()
            return
        }
        val engine = tts
        if (engine != null && ttsReady) {
            speakNow(engine, text, BubbleTtsMode.ANSWER)
            return
        }
        pendingSpeech = text
        if (engine == null) {
            tts = TextToSpeech(service) { status -> onTtsInitialized(status) }
                .also(::installTtsListener)
        }
    }

    private fun onMessageSpeakTapped(index: Int, rawText: String) {
        if (voiceApproval != null || confirmState != BubbleConfirmState.Idle) return
        when (
            val decision = BubbleVoicePlaybackPolicy.toggleMessagePlayback(
                currentMode = ttsMode,
                currentSpeakingIndex = speakingMessageIndex,
                tappedIndex = index,
                messageText = rawText,
            )
        ) {
            BubbleSpeakToggle.Stop -> stopTts()
            BubbleSpeakToggle.Ignore -> Unit
            is BubbleSpeakToggle.Speak -> {
                // Manual playback stops any active dictation so TTS and mic never overlap.
                abandonVoice(render = true)
                speakAnswer(
                    text = decision.speechText,
                    messageIndex = decision.messageIndex,
                    followUpAfterTts = false,
                )
            }
        }
    }

    private fun installTtsListener(engine: TextToSpeech) {
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit

            override fun onDone(utteranceId: String?) {
                // Binder thread: every reducer and view call runs on main.
                scope.launch { onTtsUtteranceFinished(utteranceId, failed = false) }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                scope.launch { onTtsUtteranceFinished(utteranceId, failed = true) }
            }

            override fun onError(utteranceId: String?, errorCode: Int) {
                scope.launch { onTtsUtteranceFinished(utteranceId, failed = true) }
            }
        })
    }

    private fun onTtsUtteranceFinished(utteranceId: String?, failed: Boolean) {
        if (utteranceId == null || utteranceId != activeUtteranceId) return
        val finishedMode = ttsMode
        activeUtteranceId = null
        ttsMode = BubbleTtsMode.IDLE
        abandonTtsAudioFocus()
        when (finishedMode) {
            BubbleTtsMode.CONFIRM -> dispatchConfirm(
                if (failed) BubbleConfirmEvent.TtsUnavailable else BubbleConfirmEvent.TtsDone,
            )
            BubbleTtsMode.ANSWER -> onAnswerSpeechFinished()
            BubbleTtsMode.IDLE -> Unit
        }
    }

    private fun onAnswerSpeechFinished() {
        val shouldFollowUp = pendingFollowUpAfterTts
        pendingFollowUpAfterTts = false
        speakingMessageIndex = null
        if (ttsMode == BubbleTtsMode.ANSWER) ttsMode = BubbleTtsMode.IDLE
        abandonTtsAudioFocus()
        updateSpeakerButtons()
        if (shouldFollowUp &&
            visible &&
            voiceApproval == null &&
            confirmState == BubbleConfirmState.Idle &&
            input?.text.isNullOrBlank()
        ) {
            openForVoiceFollowUp()
        }
    }

    private fun onTtsInitialized(status: Int) {
        scope.launch {
            if (status != TextToSpeech.SUCCESS) {
                failTts()
                return@launch
            }
            val engine = tts ?: return@launch
            if (!selectSpanishVoice(engine)) {
                failTts()
                return@launch
            }
            runCatching { engine.setAudioAttributes(ttsAudioAttributes()) }
            // The engine is configured even when the loop was cancelled while
            // it started, so the next read-back speaks without waiting again.
            ttsReady = true
            val queued = pendingSpeech
            pendingSpeech = null
            if (queued == null) {
                ttsMode = BubbleTtsMode.IDLE
                return@launch
            }
            when (ttsMode) {
                BubbleTtsMode.CONFIRM -> {
                    if (confirmState is BubbleConfirmState.Speaking) {
                        speakNow(engine, queued, BubbleTtsMode.CONFIRM)
                    } else {
                        ttsMode = BubbleTtsMode.IDLE
                    }
                }
                BubbleTtsMode.ANSWER -> speakNow(engine, queued, BubbleTtsMode.ANSWER)
                BubbleTtsMode.IDLE -> Unit
            }
        }
    }

    /** `es-CL` first, then plain Spanish, as the task names. */
    private fun selectSpanishVoice(engine: TextToSpeech): Boolean {
        if (isLanguageUsable(engine.setLanguage(Locale.forLanguageTag("es-CL")))) return true
        return isLanguageUsable(engine.setLanguage(Locale.forLanguageTag("es")))
    }

    private fun isLanguageUsable(result: Int): Boolean =
        result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED

    private fun ttsAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun requestTtsAudioFocus() {
        val audio = service.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        abandonTtsAudioFocus()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(ttsAudioAttributes())
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS ||
                    change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT
                ) {
                    scope.launch {
                        if (ttsMode == BubbleTtsMode.ANSWER) stopTts()
                    }
                }
            }
            .build()
        ttsAudioFocusRequest = request
        runCatching { audio.requestAudioFocus(request) }
    }

    private fun abandonTtsAudioFocus() {
        val request = ttsAudioFocusRequest ?: return
        ttsAudioFocusRequest = null
        val audio = service.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { audio.abandonAudioFocusRequest(request) }
    }

    private fun speakNow(engine: TextToSpeech, text: String, mode: BubbleTtsMode) {
        val prefix = if (mode == BubbleTtsMode.CONFIRM) TTS_UTTERANCE_ID else TTS_ANSWER_UTTERANCE_PREFIX
        val utteranceId = "$prefix-${++ttsUtteranceSeq}"
        activeUtteranceId = utteranceId
        ttsMode = mode
        requestTtsAudioFocus()
        val result = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
        if (result == TextToSpeech.ERROR) {
            activeUtteranceId = null
            ttsMode = BubbleTtsMode.IDLE
            abandonTtsAudioFocus()
            if (mode == BubbleTtsMode.CONFIRM) {
                dispatchConfirm(BubbleConfirmEvent.TtsUnavailable)
            } else {
                onAnswerSpeechFinished()
            }
        }
    }

    private fun failTts() {
        val previousMode = ttsMode
        ttsFailed = true
        ttsReady = false
        pendingSpeech = null
        activeUtteranceId = null
        ttsMode = BubbleTtsMode.IDLE
        abandonTtsAudioFocus()
        if (previousMode == BubbleTtsMode.CONFIRM || confirmState is BubbleConfirmState.Speaking) {
            dispatchConfirm(BubbleConfirmEvent.TtsUnavailable)
        } else if (previousMode == BubbleTtsMode.ANSWER) {
            onAnswerSpeechFinished()
        }
    }

    private fun stopTts() {
        pendingSpeech = null
        activeUtteranceId = null
        ttsMode = BubbleTtsMode.IDLE
        speakingMessageIndex = null
        pendingFollowUpAfterTts = false
        abandonTtsAudioFocus()
        updateSpeakerButtons()
        try {
            tts?.stop()
        } catch (error: Exception) {
            Log.w(TAG, "could not stop the spoken prompt: ${error.javaClass.simpleName}")
        }
    }

    private fun shutdownTts() {
        pendingSpeech = null
        activeUtteranceId = null
        ttsMode = BubbleTtsMode.IDLE
        speakingMessageIndex = null
        pendingFollowUpAfterTts = false
        ttsReady = false
        abandonTtsAudioFocus()
        val engine = tts
        tts = null
        if (engine == null) return
        try {
            engine.stop()
            engine.shutdown()
        } catch (error: Exception) {
            Log.w(TAG, "could not shut TextToSpeech down: ${error.javaClass.simpleName}")
        }
    }

    private fun updateSpeakerButtons() {
        val activeIndex = if (ttsMode == BubbleTtsMode.ANSWER) speakingMessageIndex else null
        speakingMessageButtons.forEach { (index, button) ->
            applySpeakerButtonStyle(button, speaking = (activeIndex == index))
        }
    }

    private fun applySpeakerButtonStyle(button: ImageView, speaking: Boolean) {
        button.setImageResource(if (speaking) R.drawable.ic_bubble_stop else R.drawable.ic_bubble_speak)
        button.imageTintList = ColorStateList.valueOf(
            if (speaking) style.primary else style.textSecondary,
        )
        button.background = glassSurface(
            fill = style.inputFill,
            radiusDp = 15,
            strokeColor = if (speaking) style.primary else style.glassOutline,
        )
        button.contentDescription = if (speaking) {
            "Detener lectura de la respuesta"
        } else {
            "Escuchar esta respuesta"
        }
    }

    // --- voice answer & follow-up (T17 + spoken agent replies) ------------

    /**
     * Runs after every chat emission. A dictated turn speaks its finished
     * answer (or error) aloud; when the answer ends in a question, the follow-up
     * microphone opens right after TTS finishes so IDUPI never records itself.
     */
    private fun handleTurnVoiceOutput(
        previousPhase: BubbleChatPhase,
        state: BubbleChatState,
    ) {
        if (!visible) return
        val plan = BubbleVoicePlaybackPolicy.planTurnSpeech(
            previousPhase = previousPhase,
            state = state,
            origin = requestOrigin,
            confirmActive = confirmState != BubbleConfirmState.Idle,
            voiceApprovalActive = voiceApproval != null,
        ) ?: return
        if (plan.followUpAfterTts && mode == BubbleMode.COLLAPSED) expand()
        speakAnswer(
            text = plan.speechText,
            messageIndex = plan.messageIndex,
            followUpAfterTts = plan.followUpAfterTts,
        )
    }

    /**
     * Shows the answer (the panel already renders it) and leaves the mic
     * listening. Expanding undocks first, and nothing here shows the keyboard:
     * T16 keeps the IME owner's choice. T23: the reply she dictates is sent
     * straight to the agent as the next request (no read-back).
     */
    private fun openForVoiceFollowUp() {
        if (mode == BubbleMode.COLLAPSED) expand()
        if (voiceState is BubbleVoiceState.Listening ||
            voiceState == BubbleVoiceState.RequestingPermission
        ) {
            return
        }
        dispatchVoice(
            BubbleVoiceEvent.MicTapped(
                permissionGranted = MicPermission.isGranted(service),
                recognizerAvailable = inBubbleRecognitionAvailable(),
            ),
        )
    }

    // --- interaction ------------------------------------------------------

    /**
     * Moves the expanded window by its header (T15), clamped to the screen.
     *
     * The header is a plain row; the minimize and Alertas icon buttons are
     * clickable children and consume their own taps before this listener sees
     * them, so dragging can only start on the title, the mark or the empty
     * header space.
     */
    private fun installPanelDrag(header: View, page: BubblePage) {
        val touchSlop = ViewConfiguration.get(service).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var startX = 0
        var startY = 0
        var moving = false
        header.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = event.rawX
                    downRawY = event.rawY
                    val start = if (page == BubblePage.NOTICES) panelPosition ?: position else position
                    startX = start.first
                    startY = start.second
                    moving = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!moving && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        moving = true
                    }
                    if (moving) {
                        val screen = screenSize()
                        val spec = panelSpec(page, screen)
                        val next = BubbleOverlayPosition.clamped(
                            startX + dx.roundToInt(),
                            startY + dy.roundToInt(),
                            spec.width,
                            spec.height,
                            screen.first,
                            screen.second,
                        )
                        if (page == BubblePage.NOTICES) {
                            val view = cardRoot ?: return@setOnTouchListener false
                            val layout = view.layoutParams as? WindowManager.LayoutParams
                                ?: return@setOnTouchListener false
                            layout.x = next.first
                            layout.y = next.second
                            runCatching { windowManager.updateViewLayout(view, layout) }
                                .onSuccess { panelPosition = next }
                        } else {
                            position = next
                            applyWindow(spec)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moving && page == BubblePage.CHAT) panelPosition = position
                    moving = false
                    true
                }
                else -> false
            }
        }
    }

    private fun installDrag(view: View) {
        val touchSlop = ViewConfiguration.get(service).scaledTouchSlop
        var downRawX = 0f
        var downRawY = 0f
        var lastRawX = 0f
        var lastRawY = 0f
        var lastMoveAt = 0L
        var startX = 0
        var startY = 0
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // Any touch resets the idle clock and cancels a pending tuck.
                    dockJob?.cancel()
                    dockJob = null
                    lastTouchAt = SystemClock.uptimeMillis()
                    if (docked) undock(animate = true)
                    downRawX = event.rawX
                    downRawY = event.rawY
                    lastRawX = event.rawX
                    lastRawY = event.rawY
                    lastMoveAt = SystemClock.uptimeMillis()
                    startX = position.first
                    startY = position.second
                    dragging = false
                    pillLiquid?.splash(0.32f)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downRawX
                    val dy = event.rawY - downRawY
                    if (!dragging && (abs(dx) > touchSlop || abs(dy) > touchSlop)) {
                        dragging = true
                        // A drag takes over the window from the undock spring.
                        dockAnimator?.cancel()
                        dockAnimator = null
                        // A chip anchored to the old spot must not trail the
                        // circle across the screen.
                        dismissSuggestion()
                    }
                    if (dragging) {
                        val now = SystemClock.uptimeMillis()
                        val dt = ((now - lastMoveAt) / 1000f).coerceIn(0.004f, 0.08f)
                        pillLiquid?.onDragImpulse(event.rawX - lastRawX, event.rawY - lastRawY, dt)
                        lastRawX = event.rawX
                        lastRawY = event.rawY
                        lastMoveAt = now
                        val screen = screenSize()
                        val spec = currentSpec(screen)
                        position = BubbleOverlayPosition.clamped(
                            startX + dx.roundToInt(),
                            startY + dy.roundToInt(),
                            spec.width,
                            spec.height,
                            screen.first,
                            screen.second,
                        )
                        applyWindow(spec)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        val screen = screenSize()
                        val spec = currentSpec(screen)
                        val snappedLeft = BubbleOverlayPosition.snapsLeft(position.first, spec.width, screen.first)
                        position = BubbleOverlayPosition.snapped(
                            position.first,
                            position.second,
                            spec.width,
                            spec.height,
                            screen.first,
                            screen.second,
                        )
                        collapsedPosition = position
                        panelPosition = null
                        applyWindow(spec)
                        pillLiquid?.onSnapImpact(if (snappedLeft) -1f else 1f)
                        scheduleDock()
                        // A pending suggestion may have been waiting for the drag.
                        onSuggestionAvailable()
                    } else if (event.actionMasked == MotionEvent.ACTION_UP) {
                        openSuggestionCard()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
    }

    private fun expand(fromNotices: Boolean = false) {
        val origin = if (!fromNotices && mode == BubbleMode.COLLAPSED) liquidAnchor() else null
        liquidMotion.cancel()
        if (fromNotices) {
            hideNoticesForNavigation()
        } else {
            // Direct assistant openings retain the original chip dismissal behavior.
            dismissSuggestion()
        }
        cancelDock()
        val screen = screenSize()
        collapsedPosition = position
        val spec = panelSpec(BubblePage.CHAT, screen)
        position = expandedPosition(spec, screen, anchorToBubble = !fromNotices)
        panelPosition = position
        mode = BubbleMode.EXPANDED
        focusState = BubbleFocusState(expanded = true)
        cancelIdleAnimation()
        applyWindow(spec, deferBlur = origin != null)
        buildPanel(animate = fromNotices)
        render()
        if (origin != null) {
            val chatPanel = panel
            if (chatPanel != null) {
                liquidPhysics.setTargetFill(BubbleLiquidPhysics.DRAINED_FILL)
                liquidMotion.open(
                    panel = chatPanel,
                    anchor = origin,
                    style = style,
                    cornerRadiusPx = dp(PANEL_CORNER_DP).toFloat(),
                    onSettled = {
                        if (mode == BubbleMode.EXPANDED && panel === chatPanel) {
                            applyWindow(currentSpec(screenSize()))
                        }
                    },
                )
            }
        }
        controller.resume()
    }

    /**
     * @param endSession false only for the agent's working collapse (T7): a
     *   session-only panel (Dashboard or system assistant) shrinks to the
     *   circle while the turn runs and lives on until the owner minimizes it.
     */
    private fun collapse(keepFollowing: Boolean = false, endSession: Boolean = true, animate: Boolean = false) {
        val shouldAnimateClose = animate && mode == BubbleMode.EXPANDED
        if (shouldAnimateClose) {
            liquidPhysics.setTargetFill(BubbleLiquidPhysics.DRAINED_FILL)
            liquidMotion.close(
                panel = panel,
                anchor = liquidAnchor(),
                style = style,
                cornerRadiusPx = dp(PANEL_CORNER_DP).toFloat(),
                onProgress = { progress ->
                    val baseAlpha = if (docked) style.dockedAlpha else 1f
                    pill?.alpha = baseAlpha * (1f - BubbleLiquidMorph.smoothstep(0.02f, 0.22f, progress))
                },
                onAbsorbed = {
                    pill?.alpha = if (docked) style.dockedAlpha else 1f
                    pillLiquid?.absorbFromClose(cueCount() > 0, chatState.isBusy)
                },
            )
        } else {
            liquidMotion.cancel()
        }
        // T21/T23: the spoken loop dies with the panel; a routed approval falls
        // back to its notification and the request text stays in the field.
        cancelConfirmLoop()
        stopTts()
        // T11: a collapsed bubble must not keep the microphone open.
        abandonVoice(render = false)
        hideKeyboard()
        input?.clearFocus()
        // T17: a dictated request still in flight keeps following while the
        // bubble is minimized, so a question answer can reopen it with the mic
        // ready. A typed request keeps the T6/T18 rule: minimizing stops the
        // poll and this turn stops approving steps on the phone.
        if (!keepFollowing && (requestOrigin != BubbleRequestOrigin.DICTATED || !chatState.isBusy)) {
            controller.close()
        }
        focusState = BubbleFocusState()
        val screen = screenSize()
        val spec = BubbleWindowSpecs.forMode(
            BubbleMode.COLLAPSED,
            BASE_FLAGS,
            screen.first,
            screen.second,
            density,
        )
        position = BubbleOverlayPosition.snapped(
            collapsedPosition.first,
            collapsedPosition.second,
            spec.width,
            spec.height,
            screen.first,
            screen.second,
        )
        mode = BubbleMode.COLLAPSED
        applyWindow(spec)
        buildPill()
        render()
        scheduleDock()
        // T5 follow-up: a pending suggestion that waited for the panel to
        // close can be shown now; the same for pending Navi alerts.
        onSuggestionAvailable()
        onAlertsAvailable()
        if (endSession) endPanelOnlySession()
    }

    private fun updateInboxWindowAvailability() {
        val routingActive = bubbleSettingsLoaded && bubbleEnabled && phoneControlEnabled &&
            AccessibilityControlState.connected
        InboxAlertHost.setWindowVisible(routingActive && visible && root != null)
        if (InboxAlertHost.setBubbleRoutingActive(routingActive)) {
            QuietChannelManager.onBubbleAvailabilityChanged()
            if (routingActive) {
                scope.launch(Dispatchers.IO) { InboxCaptureController.scanNow() }
            }
        }
    }

    private fun endPanelOnlySession() {
        // assistant-key T1: a panel opened by the system assistant lasts for
        // that session. Ending it lets the service gate hide a temporary panel
        // again; with the owner's bubble setting on, the pill simply stays.
        assistantSessionEnded?.let { ended ->
            assistantSessionEnded = null
            ended()
        }
        // phone-dashboard T2: a panel opened from the Dashboard while the gate
        // had it hidden lasts for this request only.
        if (ownerRequestSessionOnly) {
            ownerRequestSessionOnly = false
            setVisible(false)
        }
    }

    // --- auto collapse while the agent works (T7) --------------------------

    /**
     * Applies [BubbleTurnPanel] on every chat emission. A request started from
     * the expanded panel collapses it before the agent reads the screen; the
     * answer (or the error) opens it again so the owner reads it without
     * tapping. A bubble approval and the T17 voice follow-up still expand the
     * panel on their own paths.
     */
    private fun applyTurnPanel(previousPhase: BubbleChatPhase, state: BubbleChatState) {
        when (BubbleTurnPanel.onPhaseChange(previousPhase, state.phase, mode)) {
            BubbleTurnPanelAction.COLLAPSE -> collapseForTurn()
            BubbleTurnPanelAction.EXPAND -> expand()
            BubbleTurnPanelAction.NONE -> Unit
        }
    }

    /**
     * Collapses without stopping the poll: the answer must be able to reopen
     * the panel. A session-only panel (the Dashboard with the bubble setting
     * off, or the system assistant) shrinks to the circle too but keeps its
     * session: the owner's live check showed a panel that stayed open covering
     * the screen while the agent navigated (turn pat-f741174ac8c6).
     */
    private fun collapseForTurn() {
        if (mode != BubbleMode.EXPANDED || !visible || root == null) return
        collapse(keepFollowing = true, endSession = false)
    }

    private fun sendDraft() {
        // T21/T23: the send button works at any moment; sending while the
        // spoken loop runs stops the loop first. This is also the path the
        // dictated transcript uses, so typed and dictated sends stay identical.
        cancelConfirmLoop()
        stopTts()
        val text = input?.text?.toString().orEmpty()
        if (text.isBlank()) return
        val dictated = dictatedDraft
        // A live recognizer must not drop a late transcript into the field the
        // request is leaving from.
        abandonVoice(render = true)
        input?.setText("")
        dictatedDraft = false
        // T17: remember how the owner asked. Only a dictated request may reopen
        // the microphone when the answer is a question.
        requestOrigin = if (dictated) {
            BubbleRequestOrigin.DICTATED
        } else {
            BubbleRequestOrigin.TYPED
        }
        // The service can start in a process where MainActivity never ran, so
        // the shared client may still point at the emulator default.
        IduPiClientProvider.configureFromStorage(service)
        controller.send(text)
    }

    private fun hideKeyboard() {
        val manager = service.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
        input?.let { manager?.hideSoftInputFromWindow(it.windowToken, 0) }
    }

    // --- keyboard and navigation (T16) ------------------------------------

    /**
     * Runs the pure [BubbleFocusReducer] and applies its actions. Called from
     * the root view's key/touch dispatch and from the panel controls, all on the
     * main thread, so every [WindowManager] call below stays there.
     *
     * @return true when the bubble consumed the event (BACK must not reach the
     *   system then).
     */
    private fun handleFocusEvent(event: BubbleFocusEvent): Boolean {
        val decision = BubbleFocusReducer.reduce(focusState, event)
        if (!decision.handled) return false
        focusState = decision.state
        decision.actions.forEach(::applyFocusAction)
        return true
    }

    private fun applyFocusAction(action: BubbleFocusAction) {
        when (action) {
            BubbleFocusAction.HideKeyboard -> hideKeyboard()
            BubbleFocusAction.ClearFieldFocus -> input?.clearFocus()
            BubbleFocusAction.ReleaseWindowFocus -> setWindowFocusable(false)
            BubbleFocusAction.AcquireWindowFocus -> setWindowFocusable(true)
            BubbleFocusAction.RequestFieldFocus -> input?.requestFocus()
            BubbleFocusAction.ShowKeyboard -> showKeyboard()
            BubbleFocusAction.CollapsePanel -> collapse(animate = true)
        }
    }

    /**
     * Toggles `FLAG_NOT_FOCUSABLE` on the live expanded window. Releasing focus
     * gives BACK and system navigation back to the app behind; taking it back
     * lets the IME reach the field again.
     */
    private fun setWindowFocusable(focusable: Boolean) {
        if (mode != BubbleMode.EXPANDED) return
        val layoutParams = params ?: return
        val view = root ?: return
        val effective = BubbleWindowSpecs.withFocus(currentSpec(screenSize()), focusable)
        layoutParams.flags = effective.flags
        applyBlur(layoutParams)
        try {
            windowManager.updateViewLayout(view, layoutParams)
        } catch (error: Exception) {
            Log.w(TAG, "could not toggle bubble focus: ${error.javaClass.simpleName}")
        }
    }

    /** Posted so it runs after the window has accepted the focus flag change. */
    private fun showKeyboard() {
        val field = input ?: return
        field.post {
            // An outside touch may have released focus before this ran.
            if (!focusState.windowFocusable) return@post
            val manager =
                service.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            manager?.showSoftInput(field, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    // --- edge docking (T10) -----------------------------------------------

    /** Arms the idle timer that tucks the resting circle off its edge. */
    private fun scheduleDock() {
        dockJob?.cancel()
        if (mode != BubbleMode.COLLAPSED) return
        // T5: while the suggestion dot is up the circle stays fully visible,
        // so the first tap opens its card instead of only un-docking.
        if (SuggestionBubbleStateMachine.dotVisible(suggestionState)) return
        val armedAt = SystemClock.uptimeMillis()
        lastTouchAt = armedAt
        dockJob = scope.launch {
            delay(BubbleDock.IDLE_BEFORE_DOCK_MILLIS)
            if (!visible || docked || dragging) return@launch
            if (!BubbleDock.shouldDock(
                    nowMillis = SystemClock.uptimeMillis(),
                    lastTouchMillis = lastTouchAt,
                    dragging = dragging,
                    expanded = mode == BubbleMode.EXPANDED,
                )
            ) {
                return@launch
            }
            dock()
        }
    }

    private fun cancelDock() {
        dockJob?.cancel()
        dockJob = null
        recordingJob?.cancel()
        recordingJob = null
        if (docked) undock(animate = false)
    }

    private fun dock() {
        if (docked || mode != BubbleMode.COLLAPSED) return
        // A pending suggestion keeps the whole circle (and its dot) visible.
        if (SuggestionBubbleStateMachine.dotVisible(suggestionState)) return
        docked = true
        animateDock(dockedTarget = true, spring = false)
        // The badge moves to the visible side of the tucked circle.
        updateBadgePlacement()
    }

    private fun undock(animate: Boolean) {
        if (!docked) return
        docked = false
        if (animate) {
            animateDock(dockedTarget = false, spring = true)
        } else {
            dockAnimator?.cancel()
            dockAnimator = null
            pill?.alpha = 1f
            applyWindow(currentSpec(screenSize()))
        }
        updateBadgePlacement()
    }

    /**
     * Slides the window's `x` between the docked and snapped positions with
     * `updateViewLayout` on the main thread. The spring back overshoots a touch
     * so the circle settles instead of stopping dead.
     */
    private fun animateDock(dockedTarget: Boolean, spring: Boolean) {
        val layoutParams = params ?: return
        val view = root ?: return
        val circle = pill ?: return
        val screen = screenSize()
        val spec = currentSpec(screen)
        val dockedX = BubbleOverlayPosition.docked(
            position.first,
            spec.width,
            screen.first,
            DOCK_PEEK_FRACTION,
        )
        val targetX = if (dockedTarget) dockedX else position.first
        val targetAlpha = if (dockedTarget) style.dockedAlpha else 1f
        val fromX = layoutParams.x
        val fromAlpha = circle.alpha
        dockAnimator?.cancel()
        dockAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BubbleDock.ANIMATION_MILLIS
            interpolator = if (spring) OvershootInterpolator(1.4f) else DecelerateInterpolator()
            addUpdateListener { animator ->
                // `animatedValue` is already run through the interpolator.
                val fraction = animator.animatedValue as Float
                layoutParams.x = (fromX + (targetX - fromX) * fraction).roundToInt()
                circle.alpha = (fromAlpha + (targetAlpha - fromAlpha) * fraction).coerceIn(0f, 1f)
                try {
                    windowManager.updateViewLayout(view, layoutParams)
                } catch (error: Exception) {
                    Log.w(TAG, "could not animate the bubble window: ${error.javaClass.simpleName}")
                    animator.cancel()
                }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                private var cancelled = false

                override fun onAnimationCancel(animation: android.animation.Animator) {
                    cancelled = true
                }

                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (cancelled) return
                    // Keep the logical and the real x in sync when the spring
                    // lands a pixel off.
                    layoutParams.x = if (dockedTarget) dockedX else position.first
                    if (!liquidMotion.opening && !liquidMotion.closing) {
                        circle.alpha = targetAlpha
                    }
                    try {
                        windowManager.updateViewLayout(view, layoutParams)
                    } catch (error: Exception) {
                        Log.w(TAG, "could not settle the bubble window: ${error.javaClass.simpleName}")
                    }
                }
            })
            start()
        }
    }

    private fun updateBadgePlacement() {
        val badgeView = badge ?: return
        val lp = badgeView.layoutParams as? FrameLayout.LayoutParams ?: return
        lp.gravity = badgeGravity()
        badgeView.layoutParams = lp
        val dotView = suggestionDot ?: return
        val dotLp = dotView.layoutParams as? FrameLayout.LayoutParams ?: return
        dotLp.gravity = suggestionDotGravity()
        dotView.layoutParams = dotLp
    }

    // --- rendering --------------------------------------------------------

    private fun render() {
        when (mode) {
            BubbleMode.COLLAPSED -> renderPill()
            BubbleMode.EXPANDED -> renderPanel()
        }
    }

    private fun renderPill() {
        badge?.visibility = if (approvalUi.badgeVisible) View.VISIBLE else View.GONE
        val count = cueCount()
        val dot = suggestionDot
        if (dot != null) {
            val visibleDot = count > 0 &&
                SuggestionBubbleStateMachine.dotVisible(suggestionState)
            dot.visibility = if (visibleDot) View.VISIBLE else View.GONE
            dot.text = if (count > 99) "99+" else count.toString()
            dot.contentDescription = if (count == 1) {
                "1 aviso pendiente en la burbuja"
            } else {
                "$count avisos pendientes en la burbuja"
            }
        }
        updateBadgePlacement()
        if (!liquidMotion.opening && !liquidMotion.closing) {
            pill?.alpha = if (docked) style.dockedAlpha else 1f
        }
        // phone-dashboard T7: while a turn runs the panel is tucked away as the
        // circle. The breathing animation is the "working" cue; the accent mark
        // and the description make the state explicit without new views.
        val working = chatState.isBusy
        if (count > lastBubbleCueCount) {
            pillLiquid?.splash(0.56f)
        }
        lastBubbleCueCount = count
        if (!liquidMotion.closing && !liquidMotion.opening) {
            pillLiquid?.setActivity(count > 0, working)
        }
        mark?.imageTintList = ColorStateList.valueOf(if (working) style.primary else style.markTint)
        pill?.contentDescription = if (working) {
            BubbleTurnPanel.WORKING_DESCRIPTION
        } else {
            OPEN_DESCRIPTION
        }
    }

    private fun renderPanel() {
        val messages = messagesContainer ?: return
        messages.removeAllViews()
        speakingMessageButtons.clear()
        val activeSpeakingIndex = if (ttsMode == BubbleTtsMode.ANSWER) speakingMessageIndex else null
        chatState.messages.forEachIndexed { index, message ->
            if (message.role == BubbleMessageRole.ANSWER) {
                val row = LinearLayout(service).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.TOP
                    setPadding(0, dp(4), 0, dp(4))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                val line = TextView(service).apply {
                    text = message.text
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(style.textPrimary)
                    // The answer is the thing the owner copies out of the panel.
                    setTextIsSelectable(true)
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        1f,
                    ).apply { marginEnd = dp(8) }
                }
                val speakButton = ImageView(service).apply {
                    scaleType = ImageView.ScaleType.CENTER_INSIDE
                    val pad = dp(6)
                    setPadding(pad, pad, pad, pad)
                    isClickable = true
                    isFocusable = false
                    layoutParams = LinearLayout.LayoutParams(dp(SPEAKER_ICON_DP), dp(SPEAKER_ICON_DP)).apply {
                        topMargin = dp(1)
                    }
                    setOnClickListener { onMessageSpeakTapped(index, message.text) }
                }
                applySpeakerButtonStyle(speakButton, speaking = (activeSpeakingIndex == index))
                speakingMessageButtons[index] = speakButton
                row.addView(line)
                row.addView(speakButton)
                messages.addView(row)
            } else {
                val line = TextView(service).apply {
                    text = message.text
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(
                        when (message.role) {
                            BubbleMessageRole.OWNER -> style.textPrimary
                            BubbleMessageRole.STEP -> style.textSecondary
                            BubbleMessageRole.ANSWER -> style.textPrimary
                            BubbleMessageRole.ERROR -> style.error
                        }
                    )
                    setPadding(0, dp(4), 0, dp(4))
                    if (message.role == BubbleMessageRole.OWNER) {
                        setTypeface(typeface, Typeface.BOLD)
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                }
                messages.addView(line)
            }
        }
        messagesScroll?.post { messagesScroll?.fullScroll(View.FOCUS_DOWN) }

        statusLine?.text = chatState.statusLine().orEmpty()
        statusLine?.visibility = if (chatState.statusLine() == null) View.GONE else View.VISIBLE
        retryButton?.visibility = if (chatState.canRetry) View.VISIBLE else View.GONE
        sendButton?.isEnabled = !chatState.isBusy
        sendButton?.alpha = if (chatState.isBusy) 0.5f else 1f
        approvalBanner?.visibility =
            if (approvalUi.waitingForApproval) View.VISIBLE else View.GONE
        renderVoice()
        renderConfirmPrompt()
        renderProjectPrompt()
    }

    // --- helpers ----------------------------------------------------------

    private fun screenSize(): Pair<Int, Int> {
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun pillSize(): Int =
        BubbleWindowSpecs.forMode(
            BubbleMode.COLLAPSED,
            BASE_FLAGS,
            screenSize().first,
            screenSize().second,
            density,
        ).width

    private fun currentSpec(screen: Pair<Int, Int>): BubbleWindowSpec =
        BubbleWindowSpecs.forMode(mode, BASE_FLAGS, screen.first, screen.second, density)

    private fun liquidAnchor(): LiquidAnchor {
        val circle = pill
        if (circle != null && circle.width > 0 && circle.isAttachedToWindow) {
            val offset = IntArray(2).also(circle::getLocationOnScreen)
            val radius = circle.width * circle.scaleX / 2f
            return LiquidAnchor(offset[0] + radius, offset[1] + radius, radius)
        }
        val screen = screenSize()
        val size = pillSize()
        val spot = BubbleOverlayPosition.snapped(
            collapsedPosition.first, collapsedPosition.second, size, size, screen.first, screen.second,
        )
        val radius = size / 2f
        return LiquidAnchor(spot.first + radius, spot.second + radius, radius)
    }

    private fun panelSpec(page: BubblePage, screen: Pair<Int, Int>): BubbleWindowSpec =
        BubbleWindowSpecs.forPage(page, BASE_FLAGS, screen.first, screen.second, density)

    private fun expandedPosition(
        spec: BubbleWindowSpec,
        screen: Pair<Int, Int>,
        anchorToBubble: Boolean = false,
    ): Pair<Int, Int> {
        if (anchorToBubble) {
            val bubbleSpot = if (mode == BubbleMode.COLLAPSED) position else collapsedPosition
            return BubbleOverlayPosition.anchoredPanel(
                bubbleX = bubbleSpot.first,
                bubbleY = bubbleSpot.second,
                bubbleSize = pillSize(),
                width = spec.width,
                height = spec.height,
                screenWidth = screen.first,
                screenHeight = screen.second,
                marginPx = dp(6),
            )
        }
        return BubbleOverlayPosition.panel(
            rememberedX = panelPosition?.first,
            rememberedY = panelPosition?.second,
            width = spec.width,
            height = spec.height,
            screenWidth = screen.first,
            screenHeight = screen.second,
            fallbackY = position.second,
        )
    }

    private fun applyWindow(spec: BubbleWindowSpec, deferBlur: Boolean = false) {
        val layoutParams = params ?: return
        val effective = if (mode == BubbleMode.EXPANDED) {
            // A released window keeps FLAG_NOT_FOCUSABLE across drags, rotations
            // and theme rebuilds until the owner taps the field again (T16).
            BubbleWindowSpecs.withFocus(spec, focusState.windowFocusable)
        } else {
            spec
        }
        layoutParams.width = effective.width
        layoutParams.height = effective.height
        layoutParams.flags = effective.flags
        applyBlur(layoutParams, expanded = mode == BubbleMode.EXPANDED && !deferBlur)
        layoutParams.x = windowX(effective)
        layoutParams.y = position.second
        val view = root ?: return
        try {
            windowManager.updateViewLayout(view, layoutParams)
        } catch (error: Exception) {
            Log.w(TAG, "could not update the bubble window: ${error.javaClass.simpleName}")
        }
    }

    /** The real window x: a docked circle sits past its edge, the rest snapped. */
    private fun windowX(spec: BubbleWindowSpec): Int =
        if (docked && mode == BubbleMode.COLLAPSED) {
            BubbleOverlayPosition.docked(
                position.first,
                spec.width,
                screenSize().first,
                DOCK_PEEK_FRACTION,
            )
        } else {
            position.first
        }

    /**
     * Real blur behind the expanded panel on API 31+, when the system allows
     * cross-window blur. The tiny collapsed circle never asks for blur: a
     * translucent fill is enough there and blur on a 56 dp window is not free.
     */
    private fun applyBlur(
        layoutParams: WindowManager.LayoutParams,
        expanded: Boolean = mode == BubbleMode.EXPANDED,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        val blur = expanded && windowManager.isCrossWindowBlurEnabled
        layoutParams.flags = if (blur) {
            layoutParams.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        } else {
            layoutParams.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
        }
        layoutParams.blurBehindRadius = if (blur) dp(BLUR_RADIUS_DP) else 0
    }

    private fun dp(value: Int): Int =
        (value * density).roundToInt().coerceAtLeast(1)

    private fun rounded(color: Int, radiusDp: Int, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeColor != null) setStroke(dp(1), strokeColor)
        }

    /**
     * A glass surface: translucent fill, rounded corners and a hairline rim.
     * The rim is what makes translucent panels readable over a busy app.
     */
    private fun glassSurface(fill: Int, radiusDp: Int, strokeColor: Int): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dp(radiusDp).toFloat()
            setStroke(dp(1), strokeColor)
        }

    /** Filled pill: the accent surface with its own readable ink. */
    private fun filledButton(label: String, onClick: () -> Unit): Button =
        Button(service).apply {
            text = label
            setTextColor(style.onPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTypeface(typeface, Typeface.BOLD)
            background = rounded(style.primary, radiusDp = 18)
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(16), dp(8), dp(16), dp(8))
            setOnClickListener { onClick() }
        }

    /** Glass pill: a faint fill and an ink outline, for secondary actions. */
    private fun glassButton(label: String, onClick: () -> Unit): Button =
        Button(service).apply {
            text = label
            setTextColor(style.textPrimary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            background = glassSurface(
                fill = style.inputFill,
                radiusDp = 18,
                strokeColor = style.glassOutline,
            )
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            setPadding(dp(12), dp(6), dp(12), dp(6))
            setOnClickListener { onClick() }
        }

    /** Resolves the owner's theme into the glass palette (T9). */
    private fun glassStyleOf(theme: ThemeSettings): BubbleGlassStyle {
        val colors = ThemePalettes.resolve(theme)
        return BubbleGlassStyle.from(
            bgArgb = colors.bg.toArgb(),
            cardArgb = colors.card.toArgb(),
            borderArgb = colors.border.toArgb(),
            textPrimaryArgb = colors.textPrimary.toArgb(),
            textSecondaryArgb = colors.textSecondary.toArgb(),
            primaryArgb = colors.primary.toArgb(),
            secondaryArgb = colors.secondary.toArgb(),
            isLight = colors.isLight,
        )
    }

    companion object {
        private const val TAG = "PhoneBubbleOverlay"

        /** T5 follow-up logs: outcomes only, never suggestion text or names. */
        private const val SUGGESTION_TAG = "IdupiBubble"

        /** Same recent-item window Alertas reads when a row has no suggestion. */
        private const val SUGGESTION_LOOKUP_LIMIT = 50

        /** Kept in both modes; the focus flag is the only one we toggle. */
        private const val BASE_FLAGS =
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL

        /** Fraction of the circle that stays on screen while docked (T10). */
        const val DOCK_PEEK_FRACTION = 0.55f

        /** Corner radius of the expanded glass card. */
        private const val PANEL_CORNER_DP = 22

        /** Backdrop blur radius while expanded, on API 31+. */
        private const val BLUR_RADIUS_DP = 24

        /** Idle breathing: 97% .. 100% over a slow cycle. */
        private const val IDLE_SCALE_MIN = 0.97f
        private const val IDLE_BREATH_MILLIS = 3_000L

        /** T5: the wiggle cue and how long the suggestion chip stays. */
        private const val SUGGESTION_WIGGLE_MILLIS = 400L
        private const val SUGGESTION_CHIP_MILLIS = 3_000L
        private const val SUGGESTION_CHIP_CORNER_DP = 16
        private const val HEADER_ICON_DP = 30

        /** Peak rotation of the T5 wiggle, in degrees. */
        private const val WIGGLE_DEGREES = 2.5

        /** Fill of the semantic approval banner; the stroke carries the colour. */
        private const val WARNING_FILL_ALPHA = 0.22f

        /** Compact keyboard glyph on the hide-keyboard glass button. */
        private const val HIDE_KEYBOARD_GLYPH = "⌨"

        /** Accessible name of the circle when no turn is running. */
        private const val OPEN_DESCRIPTION = "Abrir Avisos de IDUPI"

        /** Utterance id of the spoken prompt (T21/T23). */
        private const val TTS_UTTERANCE_ID = "idupi-bubble-confirm"
        private const val TTS_ANSWER_UTTERANCE_PREFIX = "idupi-bubble-answer"
        private const val SPEAKER_ICON_DP = 30

        /** White "!" on the red approval dot. */
        private val COLOR_ON_ERROR = 0xFFFFFFFF.toInt()

        /** G2: remembered project target, phone-local. */
        private const val BUBBLE_PREFS = "idupi_bubble"
        private const val KEY_PROJECT_TARGET = "project_target"

        private fun readProjectTarget(context: Context): ProjectTarget? = runCatching {
            val raw = context.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_PROJECT_TARGET, null)
            raw?.let { ProjectTarget.valueOf(it) }
        }.getOrNull()

        private fun writeProjectTarget(context: Context, target: ProjectTarget) {
            runCatching {
                context.getSharedPreferences(BUBBLE_PREFS, Context.MODE_PRIVATE)
                    .edit()
                    .putString(KEY_PROJECT_TARGET, target.name)
                    .apply()
            }
        }

        /**
         * Opens the interactive terminal on the phone. The bubble lives in an
         * accessibility service, so navigation goes through MainActivity.
         */
        private fun openProjectTerminal(context: Context, ptyId: String) {
            val intent = Intent(context, MainActivity::class.java).apply {
                addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP,
                )
                putExtra(AppNavigationIntents.EXTRA_OPEN_PTY, ptyId)
            }
            try {
                context.startActivity(intent)
            } catch (error: Exception) {
                Log.w(TAG, "could not open the project terminal: ${error.javaClass.simpleName}")
            }
        }

        /**
         * Builds the default [BubbleChatController] with offline phone-shell
         * execution + on-device AI fallback so dictated or typed bubble requests
         * keep working even when the phone has no internet or the PC is offline.
         */
        private fun defaultBubbleController(
            context: Context,
            commandExecutor: PhoneCommandExecutor?,
        ): BubbleChatController = BubbleChatController(
            clientSource = IduPiClientProvider,
            memoryRepository = PhoneMemoryProvider.getOrNull(),
            // G2: the project pick list defaults its agent from the same G1
            // preferences the Projects screen uses, remembers the last target
            // on this phone, and opens the phone terminal through MainActivity.
            projectAgentPreferences = {
                SettingsProvider.repository.terminalAgentPreferences.first()
            },
            serverTerminalAgentId = { AppSettingsProvider.terminalAgentId() },
            projectTargetMemory = { readProjectTarget(context) },
            rememberProjectTarget = { target -> writeProjectTarget(context, target) },
            openPhoneTerminal = { id -> openProjectTerminal(context, id) },
            localInstantResponder = { prompt ->
                OfflineAssistantPolicy.match(prompt)?.let { intent ->
                    executeInstantLocalIntent(context = context, intent = intent)
                }
            },
            isOfflineAiReady = { prompt ->
                if (OfflineAssistantPolicy.match(prompt) != null ||
                    OfflinePhoneActionPolicy.matchLocalInfoReply(prompt) != null ||
                    (commandExecutor != null && OfflinePhoneActionPolicy.matchDirectCommand(prompt) != null)
                ) {
                    true
                } else {
                    val enabled = try {
                        SettingsProvider.repository.inboxSettings.first().onDeviceOfflineAiEnabled
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        true
                    }
                    if (!enabled) {
                        false
                    } else {
                        val gateway = OnDeviceAiProvider.getOrNull()
                        if (gateway == null) {
                            false
                        } else {
                            val current = gateway.state.value.availability
                            val resolved = if (current == OnDeviceAiAvailability.UNKNOWN) {
                                gateway.refreshStatus()
                            } else {
                                current
                            }
                            resolved == OnDeviceAiAvailability.AVAILABLE
                        }
                    }
                }
            },
            offlineResponder = { prompt ->
                // Stage 1a: offline personal assistant intents (maps, alarms, timers, reminders, calendar, notes, recorder, memory).
                val assistantIntent = OfflineAssistantPolicy.match(prompt)
                val assistantReply = assistantIntent?.let { intent ->
                    executeOfflineAssistantIntent(
                        context = context,
                        intent = intent,
                        commandExecutor = commandExecutor,
                    )
                }
                if (assistantReply != null) {
                    return@BubbleChatController assistantReply
                }
                // Stage 1b: instant deterministic local clock/calendar or shell/system command (<1ms).
                val localInfo = OfflinePhoneActionPolicy.matchLocalInfoReply(prompt)
                val direct = if (localInfo == null) OfflinePhoneActionPolicy.matchDirectCommand(prompt) else null
                if (localInfo != null) {
                    localInfo
                } else if (direct != null && commandExecutor != null) {
                    val outcome = commandExecutor.executeOwnerLocalCommand(direct.command)
                    OfflinePhoneActionPolicy.formatCommandOutcome(direct.command, outcome)
                } else {
                    // Stage 2: on-device LLM with persistent conversation history, rolling
                    // compaction summary, and relevant Engram-style phone memories.
                    val gateway = OnDeviceAiProvider.getOrNull() ?: return@BubbleChatController null
                    val memCtx = PhoneMemoryProvider.getOrNull()?.buildPromptContext(prompt)
                    val includeAlerts = OfflinePhoneActionPolicy.shouldIncludeAlertsContext(prompt)
                    val alertsContext = if (includeAlerts) {
                        val recentNotices = try {
                            InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            emptyList()
                        }.filter { it.state == InboxItemState.OPEN }
                        OnDeviceSummaryPolicy.formatRecentAlertsContext(recentNotices).ifBlank { null }
                    } else {
                        null
                    }
                    val allowDeviceActions = alertsContext == null &&
                        OfflinePhoneActionPolicy.looksLikeDeviceAction(prompt)
                    currentCoroutineContext().ensureActive()
                    val rawReply = gateway.answerOfflinePrompt(
                        prompt = prompt,
                        recentAlertsContext = alertsContext,
                        conversationHistory = if (allowDeviceActions) {
                            emptyList()
                        } else {
                            memCtx?.recentTurns?.map { it.user to it.assistant }.orEmpty()
                        },
                        compactedSummary = if (allowDeviceActions) {
                            null
                        } else {
                            memCtx?.compactedSummary?.ifBlank { null }
                        },
                        memoryContext = memCtx?.agentContextText?.ifBlank { null },
                        allowDeviceActions = allowDeviceActions,
                    ) ?: return@BubbleChatController null
                    currentCoroutineContext().ensureActive()

                    val extractedMemories = if (alertsContext == null) {
                        PhoneMemoryPolicy.extractModelMemoriesAndCleanReply(rawReply)
                    } else {
                        null
                    }
                    if (extractedMemories != null && extractedMemories.memories.isNotEmpty()) {
                        PhoneMemoryProvider.getOrNull()?.saveMemories(extractedMemories.memories)
                    }
                    val effectiveReply = extractedMemories?.cleanReply?.ifBlank { rawReply } ?: rawReply

                    val parsed = OfflinePhoneActionPolicy.parseModelActionAndReply(effectiveReply)
                    if (allowDeviceActions && parsed.action != null && commandExecutor != null) {
                        val outcome = commandExecutor.executeOwnerLocalCommand(parsed.action.command)
                        OfflinePhoneActionPolicy.formatCommandOutcome(parsed.action.command, outcome)
                    } else {
                        parsed.reply
                    }
                }
            },
        )

        private suspend fun executeInstantLocalIntent(
            context: Context,
            intent: OfflineAssistantIntent,
        ): String? {
            val repo = PhoneMemoryProvider.getOrNull()
            return when (intent) {
                OfflineAssistantIntent.StartRecording -> withContext(Dispatchers.IO) {
                    OfflineVoiceRecorder.start(context).message
                }
                OfflineAssistantIntent.StopRecording -> withContext(Dispatchers.IO) {
                    OfflineVoiceRecorder.stop(context).message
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
                    "Nota guardada en tu bloc de notas de IDUPI: «${intent.text}»."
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
                else -> null
            }
        }

        private suspend fun executeOfflineAssistantIntent(
            context: Context,
            intent: OfflineAssistantIntent,
            commandExecutor: PhoneCommandExecutor?,
        ): String? {
            executeInstantLocalIntent(context = context, intent = intent)?.let { return it }
            val repo = PhoneMemoryProvider.getOrNull()
            return when (intent) {
                OfflineAssistantIntent.StartRecording,
                OfflineAssistantIntent.StopRecording,
                OfflineAssistantIntent.RecordingStatus,
                is OfflineAssistantIntent.SaveNote,
                OfflineAssistantIntent.ListNotes,
                OfflineAssistantIntent.ListReminders,
                is OfflineAssistantIntent.DirectMemoryRecall,
                -> null
                is OfflineAssistantIntent.OpenMaps -> {
                    val cmd = if (intent.query.isNullOrBlank()) {
                        PhoneCommand.OpenApp("local-offline", null, "mapa")
                    } else {
                        PhoneCommand.SystemControl(
                            id = "local-offline",
                            expiresAt = null,
                            action = SystemAction.OPEN_URL,
                            value = OfflineAssistantPolicy.buildGeoUri(intent.query),
                        )
                    }
                    if (commandExecutor != null) {
                        val outcome = commandExecutor.executeOwnerLocalCommand(cmd)
                        if (outcome.ok) {
                            if (intent.query.isNullOrBlank()) "Abriendo mapas."
                            else "Abriendo mapas con indicaciones hacia «${intent.query}»."
                        } else {
                            OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                        }
                    } else {
                        null
                    }
                }
                OfflineAssistantIntent.OpenStopwatch -> {
                    val cmd = PhoneCommand.OpenApp("local-offline", null, "cronometro")
                    commandExecutor?.let {
                        val outcome = it.executeOwnerLocalCommand(cmd)
                        if (outcome.ok) "Abriendo el reloj para el cronómetro."
                        else OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                    }
                }
                is OfflineAssistantIntent.SetAlarm -> {
                    val hhmm = String.format(Locale.US, "%02d:%02d", intent.hour24, intent.minute)
                    val cmd = PhoneCommand.SystemControl(
                        id = "local-offline",
                        expiresAt = null,
                        action = SystemAction.ALARM,
                        value = hhmm,
                        label = intent.label,
                    )
                    commandExecutor?.let {
                        val outcome = it.executeOwnerLocalCommand(cmd)
                        if (outcome.ok) {
                            val suffix = intent.label?.let { lbl -> " ($lbl)" }.orEmpty()
                            "Alarma programada para las $hhmm$suffix."
                        } else {
                            OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                        }
                    }
                }
                is OfflineAssistantIntent.SetTimer -> {
                    val mins = intent.seconds / 60
                    val remSecs = intent.seconds % 60
                    val durationLabel = when {
                        mins > 0 && remSecs > 0 -> "$mins min $remSecs s"
                        mins > 0 -> "$mins min"
                        else -> "$remSecs s"
                    }
                    if (!intent.label.isNullOrBlank() && intent.label != "Recordatorio") {
                        repo?.saveMemory(
                            content = "Recordatorio: ${intent.label} (en $durationLabel)",
                            topicKey = "reminder/${PhoneMemoryPolicy.normalize(intent.label).split(' ').take(3).joinToString("-").ifBlank { "timer" }}-${intent.seconds}",
                            category = PhoneMemoryEntry.CATEGORY_NOTE,
                            pinned = true,
                        )
                    }
                    val cmd = PhoneCommand.SystemControl(
                        id = "local-offline",
                        expiresAt = null,
                        action = SystemAction.TIMER,
                        value = intent.seconds.toString(),
                        label = intent.label,
                    )
                    commandExecutor?.let {
                        val outcome = it.executeOwnerLocalCommand(cmd)
                        if (outcome.ok) {
                            val suffix = intent.label?.let { lbl -> " para «$lbl»" }.orEmpty()
                            "Temporizador iniciado de $durationLabel$suffix."
                        } else {
                            OfflinePhoneActionPolicy.formatCommandOutcome(cmd, outcome)
                        }
                    }
                }
                is OfflineAssistantIntent.ScheduleEvent -> {
                    val summaryText = "${if (intent.isReminder) "Recordatorio" else "Agenda"}: ${intent.title} (${intent.dateTimeLabel})"
                    repo?.saveMemory(
                        content = summaryText,
                        topicKey = "reminder/${PhoneMemoryPolicy.normalize(intent.title).split(' ').take(3).joinToString("-").ifBlank { "evento" }}-${(intent.startMillis / 60_000L).toString(16)}",
                        category = PhoneMemoryEntry.CATEGORY_NOTE,
                        pinned = true,
                    )
                    val insertIntent = Intent(Intent.ACTION_INSERT).apply {
                        data = CalendarContract.Events.CONTENT_URI
                        putExtra(CalendarContract.Events.TITLE, intent.title)
                        putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, intent.startMillis)
                        putExtra(CalendarContract.EXTRA_EVENT_END_TIME, intent.endMillis)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val opened = runCatching {
                        context.applicationContext.startActivity(insertIntent)
                        true
                    }.getOrDefault(false)
                    if (opened) {
                        "Calendario abierto para confirmar «${intent.title}» (${intent.dateTimeLabel}); también quedó guardado en tu memoria local."
                    } else {
                        "Guardé «${intent.title}» (${intent.dateTimeLabel}) en tu memoria local de recordatorios."
                    }
                }
            }
        }
    }
}

/**
 * Root view of the overlay window. A focusable accessibility overlay receives
 * BACK itself instead of the app behind (T16), so the root intercepts it before
 * any focused child and lets the bubble decide. An outside touch is delivered
 * only because the expanded spec sets `FLAG_WATCH_OUTSIDE_TOUCH`.
 */
private class BubbleRootLayout(context: Context) : FrameLayout(context) {

    var onBack: (() -> Boolean)? = null
    var onOutsideTouch: (() -> Unit)? = null
    var blockPanelTouch: (() -> Boolean)? = null

    private var backConsumed = false

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                backConsumed = onBack?.invoke() == true
            }
            return backConsumed
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            onOutsideTouch?.invoke()
            return true
        }
        if (blockPanelTouch?.invoke() == true) return true
        return super.dispatchTouchEvent(event)
    }
}
