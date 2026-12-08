package com.idupi.app.data.phone.control

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import androidx.core.content.ContextCompat
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.calendar.CalendarReporting
import com.idupi.app.data.health.HealthReporting
import com.idupi.app.data.phone.ActiveWindowPackage
import com.idupi.app.data.phone.PhoneStatusReporting
import com.idupi.app.data.phone.approval.PhoneApprovalReporting
import com.idupi.app.data.phone.approval.PhoneApprovals
import com.idupi.app.data.phone.bubble.AssistDictationHost
import com.idupi.app.data.phone.bubble.BubbleGate
import com.idupi.app.data.phone.bubble.BubbleRequestHost
import com.idupi.app.data.phone.bubble.PhoneBubbleOverlay
import com.idupi.app.data.phone.bubble.SuggestionBubbleHost
import com.idupi.app.data.phone.guardian.GuardianScheduler
import com.idupi.app.data.inbox.ForegroundAppTracker
import com.idupi.app.data.inbox.InboxAlertHost
import com.idupi.app.data.inbox.quiet.QuietChannelManager
import com.idupi.app.data.phone.tailscale.TailscaleLink
import com.idupi.app.data.phone.tailscale.TailscaleTimeouts
import com.idupi.app.data.settings.SettingsProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Executes commands queued by the PC (phone-agent T3).
 *
 * The service is the owner's explicit grant: the system only binds it after
 * "IDUPI" is enabled in the accessibility settings, and the loop additionally
 * requires the persisted "Control desde la PC" switch (default off) plus a
 * saved connection profile. Turning the switch off cancels the in-flight
 * long-poll immediately instead of waiting for it to time out.
 *
 * It also hosts [PhoneStatusReporting.start] so a phone with accessibility
 * granted keeps reporting status even when the notification listener is not
 * connected; the reporter is process-wide and idempotent.
 */
class IdupiAccessibilityService : AccessibilityService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var controlJob: Job? = null
    private var settingsJob: Job? = null
    private var inboxSettingsJob: Job? = null
    private var bubbleJob: Job? = null

    private val executor by lazy { PhoneCommandExecutor(this, PhoneApprovals.ledger(this)) }

    /** The floating bubble (phone-bubble T4); created on first use. */
    private val bubbleOverlay by lazy {
        PhoneBubbleOverlay(
            service = this,
            commandExecutor = executor,
            requestTemporarySession = ::requestSuggestionSession,
            endTemporarySession = ::endSuggestionSession,
        )
    }

    /** T10b/T9: compose text samples and the chat header for self-opened chats. */
    private val composeCapture by lazy {
        ComposeCapture(this) { followedInboxApps }
    }

    @Volatile
    private var followedInboxApps: Set<String> = emptySet()

    /**
     * True while a launch from the system assistant keeps the bubble showing
     * even though the owner's bubble setting is off (assistant-key T1). It is
     * session state only: the persisted "Burbuja de IDUPI" setting is never
     * written here, and the gate falls back to it when the session ends.
     */
    private val assistSessionActive = MutableStateFlow(false)

    /**
     * alert-actions T5: a suggested reply offered by "Abrir" may show the
     * bubble for a couple of minutes even when the owner's bubble setting is
     * off. It still requires phone control and accessibility, and it is
     * cleared when the suggestion is used, dismissed or expires.
     */
    private val suggestionSessionActive = MutableStateFlow(false)

    /**
     * Keyguard state for the bubble gate (assistant-key T5). Accessibility
     * overlays draw ABOVE the lock screen, so the bubble must stay hidden while
     * the keyguard is showing. The system broadcasts screen on/off and user
     * present; each event re-reads [KeyguardManager.isKeyguardLocked] instead
     * of inferring the state from the broadcast alone.
     */
    private val keyguardLocked = MutableStateFlow(false)

    private val keyguardManager by lazy {
        getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
    }

    private var keyguardReceiverRegistered = false

    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val keyguardReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshKeyguardLocked()
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        AccessibilityControlState.update(true)
        activeExecutor = executor
        // agent direct actions T1: the status report prefers this over the
        // stale UsageStats foreground.
        refreshActiveWindowPackage()
        PhoneStatusReporting.start(this)
        CalendarReporting.start(this)
        HealthReporting.start(this)

        // phone-guardian T2: the service is the long-lived host that registers
        // the screen-off pass and keeps the 6 h schedule alive.
        GuardianScheduler.attach(this)

        // phone-shell T9: the accessibility service starts at boot and hosts
        // the pollers, so this is the earliest reliable link check. It runs
        // off the main thread; a failure only means Tailscale is missing or
        // the broadcast was rate-limited.
        scope.launch { TailscaleLink.ensureConnected(this@IdupiAccessibilityService, trigger = "start") }
        registerNetworkRecovery()

        // assistant-key T5: read the current lock state before the first gate
        // emission and keep it fresh for the whole binding.
        refreshKeyguardLocked()
        registerKeyguardReceiver()

        // assistant-key T1: the exported ASSIST/VOICE_ASSIST activity reaches
        // the overlay through this process-wide host. The service being bound
        // IS the accessibility grant, so the request can open the panel even
        // when the owner's bubble setting is off (temporary session).
        AssistDictationHost.attach {
            // assistant-key T5: never attach an overlay above the keyguard.
            // The activity already asked for the unlock, so this is a
            // fail-closed guard for any other launch path, not the normal one.
            refreshKeyguardLocked()
            if (keyguardLocked.value) {
                false
            } else {
                assistSessionActive.value = true
                val opened = bubbleOverlay.openForAssistantDictation {
                    assistSessionActive.value = false
                }
                // A window that could not be drawn leaves no temporary session
                // behind; the activity falls back to the app-with-hint path.
                if (!opened) assistSessionActive.value = false
                opened
            }
        }

        settingsJob?.cancel()
        settingsJob = scope.launch {
            SettingsProvider.repository.phoneControlEnabled.collect { enabled ->
                if (enabled) {
                    startControlLoop()
                    // Risky commands wait for the owner; poll while control is on.
                    PhoneApprovalReporting.start(this@IdupiAccessibilityService)
                } else {
                    stopControlLoop()
                    PhoneApprovalReporting.stop()
                }
            }
        }

        // T10b: compose capture only for messaging apps the owner follows.
        inboxSettingsJob?.cancel()
        inboxSettingsJob = scope.launch {
            SettingsProvider.repository.inboxSettings.collect { settings ->
                followedInboxApps = settings.followedApps
            }
        }

        // The bubble needs the owner's setting AND phone control; the service
        // being bound IS the accessibility grant (phone-bubble T4). A launch
        // from the system assistant overrides those settings for its session
        // (assistant-key T1), but never the keyguard (assistant-key T5).
        // WindowManager.addView/removeView must run on the main thread, so this
        // collector overrides the service's IO dispatcher.
        bubbleJob?.cancel()
        bubbleJob = scope.launch(Dispatchers.Main.immediate) {
            combine(
                SettingsProvider.repository.phoneBubbleEnabled,
                SettingsProvider.repository.phoneControlEnabled,
                assistSessionActive,
                suggestionSessionActive,
                keyguardLocked,
            ) { bubble, control, assist, suggestion, locked ->
                BubbleGate.shouldShow(
                    bubbleEnabled = bubble,
                    phoneControlEnabled = control,
                    accessibilityConnected = true,
                    temporarySessionActive = assist,
                    suggestionSessionActive = suggestion,
                    keyguardLocked = locked,
                )
            }.collect { show -> bubbleOverlay.setVisible(show) }
        }
        // alert-actions T5: the overlay is created by the job above, but an
        // unbind detaches the host while keeping this service instance, so a
        // reconnect needs the listener again. Attaching also drains a pending
        // offer stored while accessibility was off.
        SuggestionBubbleHost.attach { bubbleOverlay.onSuggestionAvailable() }
        InboxAlertHost.attach { bubbleOverlay.onAlertsAvailable() }

        // Keep bubble visibility synchronized when returning from Android Auto.
        scope.launch {
            com.idupi.app.data.car.CarConnectionMonitor.isCarConnected.collect { connected ->
                if (!connected) {
                    refreshKeyguardLocked()
                }
            }
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        bubbleOverlay.onConfigurationChanged()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val e = event ?: return
        val packageName = e.packageName?.toString()
        // Commands read the tree on demand; T5/T9/T10 need window changes and
        // the compose field events.
        when (e.eventType) {
            AccessibilityEvent.TYPE_WINDOWS_CHANGED -> {
                refreshActiveWindowPackage()
                composeCapture.onEvent(e)
            }
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                // The screen/unlock broadcasts can be missed (2026-11-27: after
                // an update installed on a locked phone the unlock never arrived
                // and the bubble stayed hidden for every later use). An app
                // reaching the foreground is a cheap, reliable moment to re-read
                // the lock.
                refreshKeyguardLocked()
                refreshActiveWindowPackage()
                ForegroundAppTracker.onForeground(packageName)
                packageName?.let(bubbleOverlay::onForegroundPackageChanged)
                composeCapture.onEvent(e)
            }
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> {
                refreshActiveWindowPackage()
                ForegroundAppTracker.onForeground(packageName)
                composeCapture.onEvent(e)
            }
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED,
            AccessibilityEvent.TYPE_VIEW_CLICKED,
            -> composeCapture.onEvent(e)
            else -> Unit
        }
    }

    override fun onInterrupt() {
        stopControlLoop()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        AccessibilityControlState.update(false)
        stopControlLoop()
        PhoneApprovalReporting.stop()
        // assistant-key T1: no launch may reach a dead service.
        AssistDictationHost.detach()
        // phone-dashboard T2: the Dashboard button must not reach an overlay
        // whose service is unbinding either.
        BubbleRequestHost.detach()
        // alert-actions T5: no wake may reach the overlay while the service is
        // unbound; a pending offer is kept for a reconnect or expires.
        SuggestionBubbleHost.detach()
        InboxAlertHost.detach()
        QuietChannelManager.onBubbleAvailabilityChanged()
        unregisterKeyguardReceiver()
        unregisterNetworkRecovery()
        assistSessionActive.value = false
        suggestionSessionActive.value = false
        bubbleOverlay.setVisible(false)
        bubbleJob?.cancel()
        bubbleJob = null
        settingsJob?.cancel()
        settingsJob = null
        inboxSettingsJob?.cancel()
        inboxSettingsJob = null
        composeCapture.reset()
        ForegroundAppTracker.onForeground(null)
        ActiveWindowPackage.update(null)
        activeExecutor = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        AccessibilityControlState.update(false)
        activeExecutor = null
        stopControlLoop()
        PhoneApprovalReporting.stop()
        AssistDictationHost.detach()
        SuggestionBubbleHost.detach()
        InboxAlertHost.detach()
        QuietChannelManager.onBubbleAvailabilityChanged()
        unregisterKeyguardReceiver()
        unregisterNetworkRecovery()
        assistSessionActive.value = false
        suggestionSessionActive.value = false
        bubbleOverlay.destroy()
        executor.destroy()
        bubbleJob?.cancel()
        bubbleJob = null
        settingsJob?.cancel()
        settingsJob = null
        inboxSettingsJob?.cancel()
        inboxSettingsJob = null
        composeCapture.reset()
        ForegroundAppTracker.onForeground(null)
        ActiveWindowPackage.update(null)
        scope.cancel()
        super.onDestroy()
    }

    /**
     * alert-actions T5: a suggested reply may show the bubble for a couple of
     * minutes even with the owner's bubble setting off. The gate still requires
     * phone control and accessibility, and the keyguard is checked again here
     * so a lock that races the offer never puts an overlay above the lock
     * screen. The persisted setting is never rewritten.
     */
    private fun requestSuggestionSession(): Boolean {
        refreshKeyguardLocked()
        if (keyguardLocked.value) return false
        suggestionSessionActive.value = true
        return true
    }

    private fun endSuggestionSession() {
        suggestionSessionActive.value = false
    }

    private fun startControlLoop() {
        if (controlJob?.isActive == true) return

        val poller = PhoneControlPoller(
            clientSource = IduPiClientProvider,
            isEnabled = { SettingsProvider.repository.phoneControlEnabled.first() },
            canPoll = { IduPiClientProvider.configureFromStorage(this) },
            execute = executor::execute,
            onTransportFailure = { error -> TailscaleTimeouts.onFailure(this, error) },
            onTransportSuccess = TailscaleTimeouts::onSuccess,
        )

        controlJob = scope.launch {
            while (isActive) {
                when (val step = poller.pollOnce()) {
                    PollStep.Stop -> break
                    PollStep.Continue -> Unit
                    is PollStep.Retry -> delay(step.delayMillis)
                }
            }
        }
    }

    private fun stopControlLoop() {
        controlJob?.cancel()
        controlJob = null
    }

    /**
     * agent direct actions T1: the package actually in front, read from the
     * accessibility tree rather than UsageStats. `rootInActiveWindow` is the
     * first truth; when the bubble itself owns it (or the root is missing),
     * the focused application window answers. IDUPI's own package is never
     * reported.
     */
    private fun refreshActiveWindowPackage() {
        val own = packageName
        val fromRoot = runCatching {
            rootInActiveWindow?.packageName?.toString()?.takeIf { it.isNotBlank() && it != own }
        }.getOrNull()
        val fromWindow = if (fromRoot != null) {
            null
        } else {
            runCatching {
                windows
                    .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
                    .firstOrNull { it.isFocused || it.isActive }
                    ?.root
                    ?.packageName
                    ?.toString()
                    ?.takeIf { it.isNotBlank() && it != own }
            }.getOrNull()
        }
        ActiveWindowPackage.update(fromRoot ?: fromWindow)
    }

    /**
     * Re-reads the keyguard and feeds the bubble gate (assistant-key T5).
     *
     * Runs on the main thread from the service lifecycle and from the screen/
     * unlock receiver, so the overlay is already hidden when the lock screen
     * appears and comes back only on a real unlock. A lock also ends the
     * temporary assistant session: unlocking must never reopen a dictation
     * panel the owner did not ask for again. The log line carries the
     * transition only, never any content.
     */
    private fun refreshKeyguardLocked() {
        val locked = keyguardManager.isKeyguardLocked
        if (locked == keyguardLocked.value) return
        keyguardLocked.value = locked
        if (locked) assistSessionActive.value = false
        Log.i(TAG, if (locked) "keyguard locked" else "keyguard unlocked")
        // A side-key press made on the lock screen is honoured by the unlock
        // that follows it, once and only inside its window.
        if (!locked && AssistDictationHost.consumeDeferred(System.currentTimeMillis())) {
            Log.i(TAG, "opening the dictation deferred to this unlock")
            AssistDictationHost.requestDictation()
        }
    }

    /**
     * Dynamic receiver: the lock state is not in a sticky broadcast, so the
     * three transitions that can change it are observed while the service is
     * bound and unregistered on unbind/destroy.
     */
    private fun registerKeyguardReceiver() {
        if (keyguardReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        ContextCompat.registerReceiver(
            this,
            keyguardReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        keyguardReceiverRegistered = true
    }

    private fun unregisterKeyguardReceiver() {
        if (!keyguardReceiverRegistered) return
        keyguardReceiverRegistered = false
        runCatching { unregisterReceiver(keyguardReceiver) }
    }

    /**
     * Phone-shell T9: any internet network becoming available asks Tailscale
     * to reconnect. It lives exactly as long as this service binding, not only
     * while the foreground service runs, because the accessibility service is
     * the component that starts at boot and hosts the pollers.
     */
    private fun registerNetworkRecovery() {
        if (networkCallback != null) return
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                scope.launch {
                    TailscaleLink.ensureConnected(this@IdupiAccessibilityService, trigger = "network")
                }
            }
        }
        runCatching {
            manager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                callback,
            )
            networkCallback = callback
        }.onFailure { error ->
            Log.w(TAG, "tailscale(network): could not register callback: ${error.javaClass.simpleName}")
        }
    }

    private fun unregisterNetworkRecovery() {
        val callback = networkCallback ?: return
        networkCallback = null
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        runCatching { manager.unregisterNetworkCallback(callback) }
    }

    companion object {
        private const val TAG = "IdupiAccessibilityService"

        /** Active owner-local command executor while the accessibility service is bound. */
        @Volatile
        var activeExecutor: PhoneCommandExecutor? = null
            private set
    }
}
