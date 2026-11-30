package com.idupi.app.data.inbox.quiet

import android.content.Context
import android.util.Log
import com.idupi.app.IduPiApp
import com.idupi.app.data.inbox.InboxAlertHost
import com.idupi.app.data.inbox.InboxConversationClosures
import com.idupi.app.data.inbox.InboxNotifier
import com.idupi.app.data.phone.shell.PhoneShellStage
import com.idupi.app.data.phone.shell.PhoneShellStatus
import com.idupi.app.data.phone.shell.ShellBridgeClient
import com.idupi.app.data.settings.SettingsProvider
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

/**
 * "Avisos solo de IDUPI" coordinator (notification-flow T7b).
 *
 * Lowering another app's channels goes through the shell helper (T7a). The
 * ledger of originals is written BEFORE each channel is touched and restored
 * on toggle-off, listener disconnect, or when the app stops being followed.
 * Every bridge call can fail while the helper is down; failures keep their
 * records and the next reconcile (bridge ready, listener connect, next capture)
 * retries.
 *
 * Log rules: tag [TAG], counts and package names only. Helper failure text is
 * recorded because it names the exception and the channel, which is what a live
 * probe reads in logcat. Message text, senders and conversation names are never
 * logged.
 */
object QuietChannelManager : QuietChannelController {

    private const val TAG = "IdupiQuiet"
    private const val RETRY_AFTER_MS = 60_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()

    private val _state = MutableStateFlow(QuietChannelState())
    override val state: StateFlow<QuietChannelState> = _state.asStateFlow()

    /** Channels already checked and known to need nothing (LOW, ringtone, deleted). */
    private val handled = mutableSetOf<QuietChannelKey>()

    /** Debounce per channel so one chatty app cannot hammer the bridge. */
    private val attemptedAt = mutableMapOf<QuietChannelKey, Long>()

    private var closureJob: Job? = null

    /** Watches the shell service so a late bridge start retries the work. */
    private var bridgeJob: Job? = null

    /**
     * Lowering is only meaningful while the system listener is capturing. A
     * bridge that becomes ready while capture is down must restore, never mute
     * an app that IDUPI would not replace with its own notice.
     */
    @Volatile
    private var listenerConnected = false

    private val context: Context get() = IduPiApp.instance

    // --- lifecycle -------------------------------------------------------

    fun onListenerConnected() {
        listenerConnected = true
        startClosureWatch()
        startBridgeWatch()
        reconcile("listener connected")
    }

    /**
     * The owner is no longer captured by IDUPI: put the source apps back at once
     * and drop IDUPI's own notices. Reconnect re-lowers when the toggle is on.
     */
    fun onListenerDisconnected() {
        listenerConnected = false
        cancelQuietNotices()
        scope.launch {
            try {
                mutex.withLock { restoreAll("listener disconnected", probeWhenEmpty = false) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "restore on disconnect failed: ${error.javaClass.simpleName}")
            }
        }
    }

    override fun onEnabled() {
        startClosureWatch()
        startBridgeWatch()
        reconcile("enabled")
    }

    override fun onDisabled() {
        cancelQuietNotices()
        reconcile("disabled")
    }

    override fun onFollowedAppsChanged() {
        reconcile("followed apps changed")
    }

    override fun onBridgeReady() {
        reconcile("bridge ready")
    }

    fun onBubbleAvailabilityChanged() {
        reconcile("bubble availability changed")
    }

    // --- captured post ---------------------------------------------------

    /**
     * A message from a followed app just arrived. If its channel is above LOW
     * and is not a call channel, record the original and lower it. Ranking
     * facts are preferred because they need no bridge call; otherwise the
     * helper lists the channels once per debounce window.
     */
    fun onCapturedPost(
        packageName: String,
        category: String?,
        ranking: QuietRankingChannel?,
        fallbackChannelId: String?,
    ) {
        if (packageName.isBlank()) return
        scope.launch {
            try {
                mutex.withLock { handleCapturedPost(packageName, category, ranking, fallbackChannelId) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "captured post handling failed: ${error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun handleCapturedPost(
        packageName: String,
        category: String?,
        ranking: QuietRankingChannel?,
        fallbackChannelId: String?,
    ) {
        val settings = SettingsProvider.repository.inboxSettings.first()
        if (!settings.quietAlertsEnabled || !InboxAlertHost.isBubbleRoutingActive()) return

        val channelId = ranking?.id ?: fallbackChannelId ?: return
        if (QuietChannelPolicy.isCallChannel(category, channelId, ranking?.name)) return

        val store = QuietChannelStore(context)
        val key = QuietChannelKey(packageName, channelId)
        if (store.load().any { QuietChannelKey(it) == key }) return
        if (key in handled) return
        if (!debounceAllows(key)) return

        if (ranking != null) {
            if (!QuietChannelPolicy.shouldLower(ranking.importance, ranking.ringtone)) {
                handled += key
                return
            }
            lowerNewChannel(packageName, channelId, ranking.importance, store)
            return
        }

        val listing = ShellBridgeClient.get(context).channels(packageName)
        val result = listing.getOrNull()
        if (result == null || !result.ok) {
            if (listing.isFailure || bridgeInactive(result?.text)) {
                _state.update { it.copy(bridgeReady = false) }
            }
            Log.w(
                TAG,
                "channel lookup failed for $packageName: " +
                    failureDetail(listing.exceptionOrNull(), result?.text),
            )
            return
        }
        val channel = result.channels.firstOrNull { it.id == channelId }
        if (channel == null || !QuietChannelPolicy.shouldLower(channel.importance, channel.ringtone)) {
            handled += key
            return
        }
        lowerNewChannel(packageName, channelId, channel.importance, store)
    }

    private suspend fun lowerNewChannel(
        packageName: String,
        channelId: String,
        originalImportance: Int,
        store: QuietChannelStore,
    ) {
        if (!store.add(QuietChannelRecord(packageName, channelId, originalImportance))) {
            Log.w(TAG, "could not persist the record for $packageName; channel left untouched")
            return
        }
        val result = ShellBridgeClient.get(context)
            .setChannelImportance(packageName, channelId, QuietChannelPolicy.TARGET_IMPORTANCE)
        val update = result.getOrNull()
        if (update?.ok == true) {
            Log.i(TAG, "lowered one channel in $packageName")
            _state.update { it.copy(recordedChannels = store.load().size) }
        } else {
            if (result.isFailure || bridgeInactive(update?.text)) {
                _state.update { it.copy(bridgeReady = false) }
            }
            Log.w(
                TAG,
                "lower failed for $packageName: " +
                    failureDetail(result.exceptionOrNull(), update?.text),
            )
        }
    }

    private fun debounceAllows(key: QuietChannelKey): Boolean {
        val now = System.currentTimeMillis()
        val last = attemptedAt[key]
        if (last != null && now - last < RETRY_AFTER_MS) return false
        attemptedAt[key] = now
        return true
    }

    // --- apply / restore -------------------------------------------------

    private fun reconcile(reason: String) {
        scope.launch {
            try {
                mutex.withLock {
                    val settings = SettingsProvider.repository.inboxSettings.first()
                    when {
                        settings.quietAlertsEnabled && listenerConnected && InboxAlertHost.isBubbleRoutingActive() ->
                            apply(settings.followedApps, reason)
                        // Enabled but not capturing: restore, and still tell the
                        // settings card whether the bridge is available.
                        settings.quietAlertsEnabled ->
                            restoreAll(reason, probeWhenEmpty = true)
                        else -> restoreAll(reason, probeWhenEmpty = false)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _state.update { it.copy(isWorking = false) }
                Log.w(TAG, "reconcile($reason) failed: ${error.javaClass.simpleName}")
            }
        }
    }

    private suspend fun apply(followedApps: Set<String>, reason: String) {
        _state.update { it.copy(isWorking = true) }
        val client = ShellBridgeClient.get(context)
        val active = client.status().getOrNull()?.active == true
        if (!active) {
            _state.update { it.copy(bridgeReady = false, isWorking = false) }
            Log.i(TAG, "apply($reason): bridge not ready")
            return
        }
        _state.update { it.copy(bridgeReady = true) }

        val store = QuietChannelStore(context)
        val packages = QuietChannelPolicy.packagesOf(followedApps)

        // A package that is no longer followed gets its channels back first.
        val removed = store.load().filter { it.packageName !in packages }
        if (removed.isNotEmpty()) {
            val restored = restoreRecords(client, store, removed, "app removed")
            Log.i(TAG, "apply($reason): restored $restored channels of removed apps")
        }

        val ledger = store.load().associateBy { QuietChannelKey(it) }.toMutableMap()
        var lowered = 0
        var failed = 0
        for (packageName in packages) {
            val listing = client.channels(packageName)
            val result = listing.getOrNull()
            if (result == null || !result.ok) {
                failed++
                if (listing.isFailure || bridgeInactive(result?.text)) {
                    _state.update { it.copy(bridgeReady = false) }
                }
                Log.w(
                    TAG,
                    "channels failed for $packageName: " +
                        failureDetail(listing.exceptionOrNull(), result?.text),
                )
                continue
            }
            for (channel in result.channels) {
                val key = QuietChannelKey(packageName, channel.id)
                val actionable = QuietChannelPolicy.shouldLower(channel.importance, channel.ringtone) &&
                    !QuietChannelPolicy.isCallChannel(null, channel.id, channel.name)
                if (!actionable) continue
                if (ledger.containsKey(key)) {
                    // A previous lowering may have failed after the record was
                    // written; the original stays the recorded value.
                    if (lowerChannel(client, packageName, channel.id)) lowered++ else failed++
                    continue
                }
                val record = QuietChannelRecord(packageName, channel.id, channel.importance)
                if (!store.add(record)) {
                    failed++
                    Log.w(TAG, "could not persist the record for $packageName")
                    continue
                }
                ledger[key] = record
                if (lowerChannel(client, packageName, channel.id)) lowered++ else failed++
            }
        }
        val recorded = store.load().size
        _state.update { it.copy(isWorking = false, recordedChannels = recorded) }
        Log.i(
            TAG,
            "apply($reason): packages=${packages.size} lowered=$lowered failed=$failed recorded=$recorded",
        )
    }

    private suspend fun lowerChannel(
        client: ShellBridgeClient,
        packageName: String,
        channelId: String,
    ): Boolean {
        val result = client.setChannelImportance(
            packageName,
            channelId,
            QuietChannelPolicy.TARGET_IMPORTANCE,
        )
        val update = result.getOrNull()
        if (update?.ok == true) return true
        if (result.isFailure || bridgeInactive(update?.text)) {
            _state.update { it.copy(bridgeReady = false) }
        }
        Log.w(
            TAG,
            "lower failed for $packageName: " +
                failureDetail(result.exceptionOrNull(), update?.text),
        )
        return false
    }

    private suspend fun restoreAll(reason: String, probeWhenEmpty: Boolean) {
        val store = QuietChannelStore(context)
        val records = store.load()
        _state.update { it.copy(recordedChannels = records.size) }
        if (records.isEmpty() && !probeWhenEmpty) {
            _state.update { it.copy(isWorking = false) }
            Log.i(TAG, "restore($reason): nothing recorded")
            return
        }
        // With records (or when the card asked) the status decides whether the
        // advanced phone access is usable right now.
        val client = ShellBridgeClient.get(context)
        val active = client.status().getOrNull()?.active == true
        if (!active) {
            _state.update { it.copy(bridgeReady = false, isWorking = false) }
            Log.i(TAG, "restore($reason): bridge not ready; ${records.size} kept")
            return
        }
        if (records.isEmpty()) {
            _state.update { it.copy(bridgeReady = true) }
            Log.i(TAG, "restore($reason): nothing recorded")
            return
        }
        _state.update { it.copy(bridgeReady = true, isWorking = true) }
        val restored = restoreRecords(client, store, records, reason)
        val kept = store.load().size
        _state.update { it.copy(isWorking = false, recordedChannels = kept) }
        Log.i(TAG, "restore($reason): restored=$restored kept=$kept")
    }

    /** Restores [records], dropping only those that succeeded or are gone. */
    private suspend fun restoreRecords(
        client: ShellBridgeClient,
        store: QuietChannelStore,
        records: List<QuietChannelRecord>,
        reason: String,
    ): Int {
        val restored = mutableSetOf<QuietChannelKey>()
        for (record in records) {
            val result = client.setChannelImportance(
                record.packageName,
                record.channelId,
                record.originalImportance,
            )
            val update = result.getOrNull()
            when {
                update?.ok == true -> restored += QuietChannelKey(record)
                update != null && QuietChannelPolicy.shouldDropUnrestorable(update.text) -> {
                    restored += QuietChannelKey(record)
                    Log.i(TAG, "restore($reason): channel gone in ${record.packageName}, record dropped")
                }
                else -> {
                    if (result.isFailure || bridgeInactive(update?.text)) {
                        _state.update { it.copy(bridgeReady = false) }
                    }
                    Log.w(
                        TAG,
                        "restore failed for ${record.packageName}: " +
                            failureDetail(result.exceptionOrNull(), update?.text),
                    )
                }
            }
        }
        store.keepOnly(QuietChannelPolicy.remainingAfterRestore(store.load(), restored))
        return restored.size
    }

    // --- quiet notices ---------------------------------------------------

    private fun startClosureWatch() {
        if (closureJob?.isActive == true) return
        closureJob = scope.launch {
            InboxConversationClosures.events.collect { conversationKey ->
                QuietNoticeDedupe.shared.forget(conversationKey)
                if (QuietNoticeRegistry.take(conversationKey)) {
                    InboxNotifier(context).cancelConversation(conversationKey)
                }
            }
        }
    }

    /**
     * The owner may enable quiet mode before the advanced phone access is up,
     * or start it later from Ajustes. Retry on the transition to active; the
     * settings screen owns the same call, so a stale watch never blocks it.
     */
    private fun startBridgeWatch() {
        if (bridgeJob?.isActive == true) return
        bridgeJob = scope.launch {
            PhoneShellStatus.state.collect { shell ->
                if (shell.stage == PhoneShellStage.BRIDGE_ACTIVE) {
                    reconcile("bridge ready")
                }
            }
        }
    }

    /** Toggle-off or disconnect: IDUPI stops standing in for the source apps. */
    private fun cancelQuietNotices() {
        val keys = QuietNoticeRegistry.drain()
        if (keys.isEmpty()) return
        val notifier = InboxNotifier(context)
        keys.forEach(notifier::cancelConversation)
        Log.i(TAG, "cancelled ${keys.size} IDUPI notices")
    }

    /** The helper provider answers this when the instrumentation is not holding the identity. */
    private fun bridgeInactive(helperText: String?): Boolean =
        helperText?.contains("puente no está activo", ignoreCase = true) == true

    private fun failureDetail(error: Throwable?, helperText: String?): String {
        if (error != null) {
            return generateSequence(error) { it.cause }
                .take(3)
                .joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message.orEmpty()}" }
        }
        return helperText.orEmpty().ifBlank { "sin detalle" }
    }
}
