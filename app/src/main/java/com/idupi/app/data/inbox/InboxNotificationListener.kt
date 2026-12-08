package com.idupi.app.data.inbox

import android.app.Notification
import android.app.PendingIntent
import android.media.AudioAttributes
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.calendar.CalendarReporting
import com.idupi.app.data.car.CarAlertThrottle
import com.idupi.app.data.car.CarAudioPolicy
import com.idupi.app.data.car.CarConnectionMonitor
import com.idupi.app.data.car.CarMessagingBridge
import com.idupi.app.data.finance.FinanceCapturePolicy
import com.idupi.app.data.finance.FinanceLedgerProvider
import com.idupi.app.data.finance.FinanceNotification
import com.idupi.app.data.finance.FinanceNotificationParser
import com.idupi.app.data.health.HealthReporting
import com.idupi.app.data.inbox.ai.OnDeviceAiAvailability
import com.idupi.app.data.inbox.ai.OnDeviceAiProvider
import com.idupi.app.data.inbox.ai.OnDeviceSummaryPolicy
import com.idupi.app.data.inbox.chat.ChatTitleStore
import com.idupi.app.data.inbox.quiet.QuietChannelManager
import com.idupi.app.data.inbox.quiet.QuietNoticeDedupe
import com.idupi.app.data.inbox.quiet.QuietNoticeRegistry
import com.idupi.app.data.inbox.quiet.QuietRankingChannel
import com.idupi.app.data.phone.PhoneStatusReporting
import com.idupi.app.data.phone.approval.AlertInteractionTurns
import com.idupi.app.data.phone.bubble.SuggestionBubbleHost
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.nav.IduCarNavNotificationHook
import com.idupi.app.domain.model.FinanceSettings
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import com.idupi.app.domain.model.InboxItemStatus
import com.idupi.app.domain.model.InboxMessageRequest
import com.idupi.app.domain.model.InboxSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Captures notifications from every app the owner follows and uploads them to
 * the owner's PC (phone-inbox T2/T3).
 *
 * Flow per post: build a plain [NotificationSnapshot], let [NotificationParser]
 * decide whether it is a message (preset id or package name as the app id, plus
 * the PackageManager label), remember the notification's own reply action for
 * T4/T5, record the conversation in [InboxSession], then upload in the
 * background through the same client [com.idupi.app.data.notification.DeliveryWatcher]
 * uses -- the shared [IduPiClientProvider], configured from the saved profile
 * because the system can start this service in a process where MainActivity
 * never ran.
 *
 * A notification removal caused by the owner (tap/swipe/app clear) marks the
 * conversation's open items handled after a short grace period. The grace
 * period is [InboxRemovalRules.REMOVAL_GRACE_MS] and it exists because
 * WhatsApp updates a conversation by cancel + re-post with the same key; a
 * re-post cancels the pending marking, so an update is never mistaken for
 * "read".
 *
 * Privacy: message text, sender and conversation only leave the phone to the
 * owner's server. This class logs app ids, counts and exception classes -- never
 * message content.
 *
 * While the listener is connected a coroutine ticks every
 * [REMINDER_TICK_MS]: it fetches the recent items, asks
 * [InboxReminderPolicy] what to do and executes it (reminder notification or
 * template auto-reply). The loop starts on [onListenerConnected] and stops on
 * [onListenerDisconnected]/[onDestroy], so losing notification access also
 * stops the reminders.
 *
 * Capture reliability (inbox capture fix T1): on connect the listener also
 * reads the notifications already in the shade (`activeNotifications`) through
 * the same parser as live posts. A failed upload is persisted in the bounded
 * [InboxRetryQueue] and drained on connect, on every tick, right after a
 * successful upload and on demand from Ajustes. Ajustes drives the on-demand
 * scan through [InboxCaptureController] and reads [InboxCaptureDiagnostics];
 * it never touches this service directly.
 */
class InboxNotificationListener : NotificationListenerService(), InboxScanHost {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** True between [onListenerConnected] and disconnect/destroy. */
    @Volatile
    private var connected = false

    /** Serialises queue drains; an overlapping drain is a no-op. */
    private val drainMutex = Mutex()

    /** Persistent failed-upload queue, app-private and bounded. */
    private val retryRepository by lazy { InboxRetryProvider.get() }
    private val localNotices by lazy { InboxLocalNoticesProvider.notices }

    /**
     * Followed app ids as last observed (phone-inbox T3). Settings changes are
     * rare and written by our own UI; a collector keeps this current so a live
     * post can be filtered without a suspend call on the system's callback.
     */
    @Volatile
    private var followedApps: Set<String> = InboxApp.defaultFollowedIds

    /** Keeps [followedApps] in sync while the listener is connected. */
    private var settingsJob: Job? = null

    /** Keeps [financeSettings] in sync while the listener is connected. */
    private var financeSettingsJob: Job? = null

    /**
     * Owner silence/VIP rules (B3/B5) as last observed. A silenced source is
     * still captured, but its upload asks the server to skip the per-message
     * agent (conversation silences), it never alerts, and its reminder is
     * suppressed unless the analysis says `high`. VIP sources always alert.
     */
    @Volatile
    private var rules: InboxRuleSet = InboxRuleSet.EMPTY

    /**
     * Finance-ledger switches as last observed (finance ledger S2). Default is
     * OFF, so a listener that starts before Ajustes has ever been opened never
     * reads a bank notification.
     */
    @Volatile
    private var financeSettings: FinanceSettings = FinanceSettings()

    /**
     * "Ocultar de la barra lo que IDUPI filtra" (B1), as last observed.
     * Default matches [InboxSettings.hideFilteredFromShade].
     */
    @Volatile
    private var hideFiltered = true

    /**
     * "Remove what IDUPI already captured from the shade" (alerts-flow A1), as
     * last observed. Applies only to an accepted upload: a queued or discarded
     * capture stays visible. Default matches [InboxSettings.clearCapturedFromShade].
     */
    @Volatile
    private var clearCaptured = true

    /** "Avisos solo de IDUPI" toggle as last observed; lowers new channels on capture. */
    @Volatile
    private var quietAlerts = false

    /** Phase 2 on-device offline AI toggle as last observed; inert on non-NPU phones. */
    @Volatile
    private var onDeviceOfflineAiEnabled = true

    /** Phase 3: mirror important incoming alerts onto Android Auto while connected to car. */
    @Volatile
    private var androidAutoAlertsEnabled = true

    /** Debounced per-conversation offline NPU summarization jobs (Phase 2). */
    private val localSummaryJobs = ConcurrentHashMap<String, Job>()
    private val lastLocalSummarySignature = ConcurrentHashMap<String, String>()

    /** Latest captured text per Android notification key for O(1) cancel staleness checks. */
    private val latestTextByKey = ConcurrentHashMap<String, String>()

    /** Serializes shade cancellation + orphaned group-summary cleanup across sibling posts. */
    private val shadeCancelMutex = Mutex()
    private val recentlyCancelledKeys = ConcurrentHashMap<String, Long>()

    /** Debounced fast refresh while freshly uploaded items are analyzing on the server. */
    private var enrichmentPollJob: Job? = null

    /** PackageManager label per package; a launcher label only changes on update. */
    private val appLabels = ConcurrentHashMap<String, String>()

    /**
     * Pending "the owner dismissed this" markings, one per notification key.
     * A re-post with the same key cancels the job.
     */
    private val pendingHandled = ConcurrentHashMap<String, Job>()

    /** Set once the saved connection profile has been applied to the client. */
    private var clientConfigured = false

    /**
     * B5: bounded, content-safe VIP names for the classifier prompt. Raw
     * settings keep the owner's spelling (the rule snapshot is normalized for
     * matching); only names are sent, never message text.
     */
    private fun vipContext(settings: InboxSettings): List<String> {
        val names = LinkedHashSet<String>()
        for (key in settings.vipConversations) {
            val conversation = InboxConversationKeys.split(key)?.second ?: key
            if (conversation.isNotBlank()) names += conversation
        }
        for (appId in settings.vipApps) {
            names += InboxApp.fromId(appId)?.label ?: appLabelOf(appId).ifBlank { appId }
        }
        return names.map { InboxConversationNormalizer.cleanText(it) }
            .filter { it.isNotBlank() }
            .take(MAX_VIP_CONTEXT)
    }

    /** Reminder/auto-reply loop, alive only while the listener is connected. */
    private var reminderJob: Job? = null

    /** Per-item progress the policy needs across ticks; process-local on purpose. */
    private val reminderStates = ConcurrentHashMap<String, ReminderState>()

    /** Last analysis status seen per item, for the one-shot "important" ping. */
    private val observedStatuses = ConcurrentHashMap<String, String>()

    /** Item ids already handed to the Navi bubble (notification-flow T3). */
    private val announcedBubbleAlerts = ConcurrentHashMap.newKeySet<String>()

    /**
     * T9: conversations opened outside IDUPI whose analysis was still running.
     * Polled until a suggested reply appears or the wait expires.
     */
    private data class AwaitingSuggestion(
        val app: String,
        val conversation: String,
        val packageName: String,
        val deadlineMillis: Long,
    )

    private val awaitingSuggestions = ConcurrentHashMap<String, AwaitingSuggestion>()

    private val notifier by lazy { InboxNotifier(this) }

    /**
     * agent direct actions T3: the `contacts`/`message` commands use the chat
     * titles this listener has seen. Persisted and bounded by the store.
     */
    private val chatTitles by lazy { ChatTitleStore(this) }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        InboxCaptureController.attach(this)
        InboxActiveNotifications.attach(this)
        InboxCaptureDiagnostics.onListenerConnected()
        startSettingsWatch()
        InboxNotifier.clearLegacyInboxPosts(this)
        startReminderLoop()
        // T7b: keep the source apps lowered while capture runs.
        QuietChannelManager.onListenerConnected()
        InboxSelfOpenHost.attach(::onSelfOpened)
        // phone-agent T2: this listener is the long-lived host that already
        // exists. The reporter is process-wide and idempotent, so T3's
        // accessibility service can start the same instance without a second loop.
        PhoneStatusReporting.start(this)
        // phone-calendar T2: the same long-lived host carries the calendar
        // reporter and its ContentObserver.
        CalendarReporting.start(this)
        // phone-health T2: the 3 h health report rides the same process.
        HealthReporting.start(this)
        // Notifications already in the shade are never re-posted by the system:
        // this scan is the only way they reach the PC.
        scope.launch { runInitialScan() }
        // Probe on-device NPU/AICore availability once so offline fallback is warm.
        scope.launch { OnDeviceAiProvider.gateway.refreshStatus() }
    }

    override fun onListenerDisconnected() {
        connected = false
        // T7b: IDUPI is no longer capturing, so the source apps must be able to
        // notify normally again. The records survive if the bridge is down and
        // the next reconcile retries the restore.
        QuietChannelManager.onListenerDisconnected()
        InboxSelfOpenHost.detach()
        InboxCaptureController.detach(this)
        InboxActiveNotifications.detach(this)
        InboxCaptureDiagnostics.onListenerDisconnected()
        stopSettingsWatch()
        stopReminderLoop()
        cancelLocalSummaryJobs()
        PhoneStatusReporting.stop()
        CalendarReporting.stop()
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?, rankingMap: RankingMap?) {
        val posted = sbn ?: return
        try {
            // R7a: Waze and Google Maps guidance feeds the cockpit bus and
            // never enters the inbox capture.
            if (IduCarNavNotificationHook.handlePosted(this, posted, SystemClock.elapsedRealtime())) {
                return
            }
            handlePosted(posted, rankingMap)
        } catch (e: Exception) {
            // A malformed notification must never crash the listener: the
            // system disables a listener that keeps dying. No content logged.
            Log.w(TAG, "could not capture notification: ${e.javaClass.simpleName}")
        }
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int
    ) {
        val removed = sbn ?: return
        val key = removed.key ?: return
        latestTextByKey.remove(key)
        // R7a: a navigation notification leaving the shade clears the arrow.
        try {
            IduCarNavNotificationHook.handleRemoved(this, removed, SystemClock.elapsedRealtime())
        } catch (e: Exception) {
            Log.w(TAG, "could not handle navigation removal: ${e.javaClass.simpleName}")
        }
        // T7b follow-up: our own quiet notice opens the source app through the
        // original content intent, so it never reaches InboxSession. A tap must
        // still close the conversation and offer the suggestion. Checked before
        // the dismissal filter on purpose: this case must not depend on it.
        quietNoticeTap(removed, reason)?.let { tap ->
            handleQuietNoticeTap(tap)
            return
        }
        if (!InboxRemovalRules.isUserDismissalReason(reason)) return
        // T9: an app-cancel is the app clearing its own notification (usually
        // because the owner opened the chat). Only count it when that app is
        // actually in front; cleanup while another app is open is not a read.
        val foreground = ForegroundAppTracker.isForeground(removed.packageName)
        if (reason == NotificationListenerService.REASON_APP_CANCEL && !foreground) return
        val entry = InboxSession.find(key) ?: return

        val removedAt = System.currentTimeMillis()
        pendingHandled.remove(key)?.cancel()
        pendingHandled[key] = scope.launch {
            delay(InboxRemovalRules.REMOVAL_GRACE_MS)
            pendingHandled.remove(key)
            // A re-post that landed before or during the grace period wins:
            // it either cancelled this job already or refreshed lastSeen.
            val latest = InboxSession.find(key)
            if (latest != null && latest.lastSeenMillis > removedAt) return@launch
            ReplyActionRegistry.drop(entry.conversationKey)
            // T9: a tap or an app-cancel in front means the owner is in the
            // chat; offer the ready suggestion to the bubble after closing.
            val offerSuggestion = foreground ||
                reason == NotificationListenerService.REASON_CLICK
            markConversationHandled(latest ?: entry, offerSuggestion)
        }
    }

    override fun onDestroy() {
        connected = false
        InboxSelfOpenHost.detach()
        InboxCaptureController.detach(this)
        InboxActiveNotifications.detach(this)
        InboxCaptureDiagnostics.onListenerDisconnected()
        stopSettingsWatch()
        stopReminderLoop()
        cancelLocalSummaryJobs()
        pendingHandled.values.forEach { it.cancel() }
        pendingHandled.clear()
        latestTextByKey.clear()
        recentlyCancelledKeys.clear()
        scope.cancel()
        super.onDestroy()
    }

    private fun handlePosted(sbn: StatusBarNotification, rankingMap: RankingMap?) {
        val snapshot = snapshotOf(sbn)
        // Finance ledger (S2): banks are normally not followed apps, so this
        // runs before NotificationParser can return null and skip the post.
        // The capture is opt-in and never changes the inbox path below.
        captureFinance(snapshot)
        val parsed = NotificationParser.parse(snapshot, followedApps)?.withPackageLabel()
        // Cache the conversation's own content intent even when this capture
        // will not be uploaded; a group summary is refused inside.
        cacheContentIntent(sbn, snapshot, parsed)
        if (parsed == null) return
        recordChatTitle(parsed)

        // An update of the same notification is not "read": cancel any pending
        // handled marking before remembering the refreshed capture.
        pendingHandled.remove(sbn.key)?.cancel()
        val facts = shadeFacts(parsed, snapshot)
        // T10: the owner's own line is a style sample, never a silent alert.
        val captured = parsed.copy(
            digestOnly = InboxSilencePolicy.digestOnly(parsed.fromOwner, facts.silenced),
            promotion = facts.promotion,
        )
        registerReplyAction(sbn, captured)
        InboxSession.remember(captured)
        if (!captured.fromOwner) {
            InboxCaptureDiagnostics.onCaptured(captured.app)
            if (captured.notificationKey.isNotBlank()) {
                latestTextByKey[captured.notificationKey] = captured.text
            }
            if (quietAlerts) {
                QuietChannelManager.onCapturedPost(
                    packageName = captured.packageName,
                    category = snapshot.category,
                    ranking = rankingChannelOf(sbn, rankingMap),
                    fallbackChannelId = sbn.notification?.channelId,
                )
            }
        }
        val groupKey = sbn.groupKey
        scope.launch {
            presentLocally(captured, groupKey, fromLivePost = true, facts = facts)
            when (upload(captured)) {
                InboxUploadOutcome.ACCEPTED -> {
                    drainRetries()
                    if (!captured.fromOwner && !captured.digestOnly) scheduleEnrichmentPoll()
                }
                InboxUploadOutcome.QUEUED -> {
                    if (!captured.fromOwner && !captured.digestOnly) {
                        scheduleLocalAiSummary(captured)
                    }
                }
                InboxUploadOutcome.DISCARDED -> Unit
            }
        }
    }

    /**
     * What the filter decided for one capture (B1/B3/B4/B5): whether it is
     * hidden from the bubble (silence rule or promotion), whether a VIP rule
     * protects it, and the facts the shade policy needs to respect system
     * notifications.
     */
    private data class CaptureShadeFacts(
        val silenced: Boolean,
        val vip: Boolean,
        val promotion: Boolean,
        val filtered: Boolean,
        val category: String?,
        val foregroundService: Boolean,
        val securityCode: Boolean,
    )

    private fun shadeFacts(message: CapturedMessage, snapshot: NotificationSnapshot): CaptureShadeFacts {
        val mail = isMailApp(message)
        val preliminaryType = InboxNotificationType.of(false, message.isGroup, mail)
        // A VIP type wins before the detector runs: if the owner explicitly
        // marked Promociones as important, that choice is honored.
        val vip = InboxRulePolicy.isVip(
            rules,
            message.app,
            message.packageName,
            message.conversation,
            preliminaryType,
        ) || InboxRulePolicy.isVip(
            rules,
            message.app,
            message.packageName,
            message.conversation,
            InboxNotificationType.PROMOTION,
        )
        // A VIP source is what the owner asked to hear: it is never demoted to
        // a promotion by the deterministic detector.
        val promotion = !message.fromOwner && !vip && InboxPromotionPolicy.isPromotion(
            PromotionProbe(
                text = message.text,
                sender = message.sender,
                conversation = message.conversation,
                app = message.app,
                packageName = message.packageName,
                isGroup = message.isGroup,
            ),
        )
        val type = InboxNotificationType.of(promotion, message.isGroup, mail)
        val silenced = InboxRulePolicy.isSilenced(
            rules,
            message.app,
            message.packageName,
            message.conversation,
            type,
        )
        return CaptureShadeFacts(
            silenced = silenced,
            vip = vip,
            promotion = promotion,
            filtered = silenced || promotion,
            category = snapshot.category,
            foregroundService = snapshot.isForegroundService,
            securityCode = InboxShadePolicy.looksLikeSecurityCode(snapshot.title, snapshot.text, message.text),
        )
    }

    private fun isMailApp(message: CapturedMessage): Boolean =
        InboxApp.fromId(message.app)?.isMail == true ||
            InboxApp.fromPackageName(message.packageName)?.isMail == true

    private fun isSilencedItem(item: InboxItem): Boolean {
        val type = InboxRulePolicy.typeOf(
            item.app,
            item.packageName,
            item.conversation,
            item.isGroup,
            item.promotion,
        )
        return item.promotion || InboxRulePolicy.isSilenced(
            rules,
            item.app,
            item.packageName,
            item.conversation,
            type,
        )
    }

    private fun isVipItem(item: InboxItem): Boolean {
        val type = InboxRulePolicy.typeOf(
            item.app,
            item.packageName,
            item.conversation,
            item.isGroup,
            item.promotion,
        )
        return InboxRulePolicy.isVip(rules, item.app, item.packageName, item.conversation, type)
    }

    /** Persist and present the capture before attempting HTTP, even on a cold start. */
    private suspend fun presentLocally(
        captured: CapturedMessage,
        groupKey: String? = null,
        fromLivePost: Boolean = false,
        facts: CaptureShadeFacts,
    ) {
        if (captured.fromOwner) return
        try {
            val saved = localNotices.record(captured)
            localNotices.state.value?.let { state ->
                InboxAlertHost.showSaved(state) { item -> isSilencedItem(item) }
            }
            val uploadStaged = saved && enqueueRetry(captured)
            var cancelledOriginal = false
            if (InboxShadePolicy.shouldCancel(
                    InboxShadeCandidate(
                        saved = uploadStaged,
                        filtered = facts.filtered,
                        clearCaptured = clearCaptured,
                        hideFiltered = hideFiltered,
                        vip = facts.vip,
                        isOngoing = false,
                        isForegroundService = facts.foregroundService,
                        category = facts.category,
                        looksLikeSecurityCode = facts.securityCode,
                    ),
                )
            ) {
                // A slower write must not cancel newer text posted under the same Android key.
                val latest = latestTextByKey[captured.notificationKey]
                if (latest == null || latest == captured.text) {
                    shadeCancelMutex.withLock {
                        val now = System.currentTimeMillis()
                        recentlyCancelledKeys.entries.removeIf { now - it.value > CANCEL_CACHE_MS }
                        recentlyCancelledKeys[captured.notificationKey] = now
                        cancelCapturedNotification(captured.notificationKey)
                        cancelOrphanedGroupSummary(captured.packageName, groupKey, captured.notificationKey)
                        cancelledOriginal = true
                    }
                }
            }
            // Retire any pre-upgrade IDUPI copy for this conversation.
            val conversationKey = inboxConversationKey(captured.app, captured.conversation)
            notifier.cancelConversation(conversationKey)
            // Phase 3 + Driving Safety 2.0: while connected to Android Auto,
            // mirror live non-filtered, non-noise alerts with burst throttling
            // so rapid group messages never spam repeated dashboard pings.
            val isDrivingNoise = CarAudioPolicy.isDrivingNoise(
                app = captured.app,
                appLabel = InboxApp.displayLabel(captured.appLabel, captured.app),
                conversation = captured.conversation,
                sender = captured.sender,
                text = captured.text,
                promotion = captured.promotion || captured.digestOnly,
            )
            if (fromLivePost &&
                cancelledOriginal &&
                !facts.filtered &&
                !captured.digestOnly &&
                !isDrivingNoise &&
                androidAutoAlertsEnabled &&
                CarConnectionMonitor.isCarConnected.value
            ) {
                val recentLines = localNotices.conversationItems(conversationKey)
                    .filter { it.state == InboxItemState.OPEN && it.text.isNotBlank() }
                    .takeLast(4)
                    .map { it.sender.ifBlank { it.conversation } to it.text }
                val shouldAlertAudibly = CarAlertThrottle.shared.shouldAudiblyAlert(
                    conversationKey = conversationKey,
                    nowMs = System.currentTimeMillis(),
                )
                CarMessagingBridge.postAlertCard(
                    context = applicationContext,
                    conversationKey = conversationKey,
                    senderLabel = captured.sender.ifBlank { captured.conversation },
                    appLabel = InboxApp.displayLabel(captured.appLabel, captured.app),
                    messageText = captured.text,
                    canReply = ReplyActionRegistry.has(conversationKey),
                    isGroup = captured.isGroup,
                    conversationTitle = captured.conversation,
                    recentMessages = recentLines,
                    alertUser = shouldAlertAudibly,
                )
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "local inbox capture failed: ${error.javaClass.simpleName}")
        } finally {
            latestTextByKey.remove(captured.notificationKey, captured.text)
        }
    }

    /** Removes a leftover FLAG_GROUP_SUMMARY when its last captured child just left the shade. */
    private fun cancelOrphanedGroupSummary(
        packageName: String,
        groupKey: String?,
        cancelledChildKey: String,
    ) {
        if (groupKey.isNullOrBlank() || packageName.isBlank()) return
        val active = try {
            activeNotifications
        } catch (_: Exception) {
            return
        } ?: return
        val sameGroup = active.filter { it != null && it.packageName == packageName && it.groupKey == groupKey }
        if (sameGroup.isEmpty()) return
        val remainingChildren = sameGroup.count { post ->
            val isSummary = ((post.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) != 0
            !isSummary && post.key != cancelledChildKey && !recentlyCancelledKeys.containsKey(post.key)
        }
        if (remainingChildren > 0) return
        sameGroup.forEach { post ->
            val isSummary = ((post.notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) != 0
            if (isSummary && !post.isOngoing) {
                recentlyCancelledKeys[post.key] = System.currentTimeMillis()
                cancelCapturedNotification(post.key)
            }
        }
    }

    /** T7b: reads channel facts from Ranking so dynamic channels lower without a list call. */
    private fun rankingChannelOf(
        sbn: StatusBarNotification,
        rankingMap: RankingMap?,
    ): QuietRankingChannel? {
        val ranking = Ranking()
        val found = runCatching { rankingMap?.getRanking(sbn.key, ranking) }.getOrNull()
        if (found != true) return null
        val channel = runCatching { ranking.channel }.getOrNull() ?: return null
        val id = channel.id ?: return null
        val usage = runCatching { channel.audioAttributes?.usage }.getOrNull()
        return QuietRankingChannel(
            id = id,
            name = channel.name?.toString(),
            importance = channel.importance,
            ringtone = usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
        )
    }

    /** "This capture is filtered by the owner's rules", for non-shade callers. */
    private fun isSilencedCapture(message: CapturedMessage): Boolean {
        val type = InboxNotificationType.of(message.promotion, message.isGroup, isMailApp(message))
        return InboxRulePolicy.isSilenced(
            rules,
            message.app,
            message.packageName,
            message.conversation,
            type,
        )
    }

    /**
     * Finance ledger (S2): one extra pure parse per post, then an app-private
     * write in the background. Nothing here touches [InboxSession], the shade,
     * the upload or the reminder loop, so inbox behaviour is unchanged.
     *
     * Privacy: only kinds and counts are ever logged; a failure records its
     * exception class.
     */
    private fun captureFinance(snapshot: NotificationSnapshot) {
        if (!FinanceCapturePolicy.shouldCapture(financeSettings, snapshot.packageName)) return
        val parsed = FinanceNotificationParser.parse(
            FinanceNotification(
                packageName = snapshot.packageName,
                title = snapshot.title.orEmpty(),
                text = snapshot.bigText ?: snapshot.text.orEmpty(),
                postedAtMillis = snapshot.postTime,
            ),
        ) ?: return
        scope.launch {
            try {
                FinanceLedgerProvider.get().addCapture(parsed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "finance capture failed: ${error.javaClass.simpleName}")
            }
        }
    }

    /** The conversation IDUPI's own quiet notice stands for, from its extras. */
    private data class QuietNoticeTap(val app: String, val conversation: String)

    private fun quietNoticeTap(sbn: StatusBarNotification, reason: Int): QuietNoticeTap? {
        if (reason != NotificationListenerService.REASON_CLICK) return null
        if (sbn.packageName != packageName) return null
        val extras = sbn.notification?.extras ?: return null
        val app = extras.getString(InboxNotifier.EXTRA_QUIET_APP)?.trim().orEmpty()
        val conversation = extras.getString(InboxNotifier.EXTRA_QUIET_CONVERSATION)
            ?.trim()
            .orEmpty()
        if (app.isEmpty() || conversation.isEmpty()) return null
        return QuietNoticeTap(app, conversation)
    }

    /**
     * T7b follow-up: the owner tapped IDUPI's quiet notice. Its content intent
     * opens the source app, so close the whole conversation and offer its
     * newest ready suggestion exactly like the self-open path does; a
     * still-analyzing conversation is awaited there.
     */
    private fun handleQuietNoticeTap(tap: QuietNoticeTap) {
        val conversationKey = inboxConversationKey(tap.app, tap.conversation)
        QuietNoticeRegistry.forget(conversationKey)
        QuietNoticeDedupe.shared.forget(conversationKey)
        ReplyActionRegistry.drop(conversationKey)
        scope.launch {
            try {
                if (!ensureClientConfigured()) return@launch
                val items = IduPiClientProvider.client.getInboxItems(LIST_LIMIT)
                closeConversationForSelfOpen(
                    app = tap.app,
                    conversation = tap.conversation,
                    items = items,
                    offerSuggestion = true,
                    nowMillis = System.currentTimeMillis(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "quiet notice tap handling failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Settings can change while the listener lives, and a live post must not
     * wait for a DataStore read: collect the persisted follow list once per
     * connection and keep the volatile field current.
     */
    private fun startSettingsWatch() {
        if (settingsJob?.isActive == true) return
        settingsJob = scope.launch {            try {
                SettingsProvider.repository.inboxSettings.collect { settings ->
                    followedApps = settings.followedApps
                    rules = InboxRuleSet.of(settings)
                    hideFiltered = settings.hideFilteredFromShade
                    clearCaptured = settings.clearCapturedFromShade
                    quietAlerts = settings.quietAlertsEnabled
                    onDeviceOfflineAiEnabled = settings.onDeviceOfflineAiEnabled
                    androidAutoAlertsEnabled = settings.androidAutoAlertsEnabled
                    // B3: a rule change takes effect on rows already offered,
                    // not only on the next capture.
                    InboxAlertHost.removeFiltered(::isSilencedItem)
                    localNotices.state.value?.let { state ->
                        InboxAlertHost.showSaved(state) { item -> isSilencedItem(item) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not observe inbox settings: ${e.javaClass.simpleName}")
            }
        }
        financeSettingsJob = scope.launch {
            try {
                SettingsProvider.repository.financeSettings.collect { settings ->
                    financeSettings = settings
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not observe finance settings: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Removes a captured notification from the shade (alerts-flow A1): always
     * for a silenced conversation, and after an accepted upload when the owner
     * asked IDUPI to clear what it captures. `cancelNotification` is a binder
     * call that throws when access was revoked mid-run; a failed cancel must
     * never crash the listener (Android disables a listener that keeps dying).
     * No notification content is logged.
     */
    private fun cancelCapturedNotification(notificationKey: String) {
        if (notificationKey.isBlank()) return
        try {
            cancelNotification(notificationKey)
        } catch (e: Exception) {
            Log.w(TAG, "could not cancel a captured notification: ${e.javaClass.simpleName}")
        }
    }

    private fun stopSettingsWatch() {
        settingsJob?.cancel()
        settingsJob = null
        financeSettingsJob?.cancel()
        financeSettingsJob = null
    }

    private fun cancelLocalSummaryJobs() {
        localSummaryJobs.values.forEach { it.cancel() }
        localSummaryJobs.clear()
        lastLocalSummarySignature.clear()
    }

    /**
     * Phase 2: when the PC is offline and this handset exposes Gemini Nano on
     * NPU (AICore), debounce incoming notifications for the same conversation
     * and summarize the stacked thread locally. Completely inert on devices
     * without AICore/NPU or once the PC reconciles the conversation.
     */
    private fun scheduleLocalAiSummary(captured: CapturedMessage) {
        if (!connected || !onDeviceOfflineAiEnabled) return
        val gateway = OnDeviceAiProvider.gateway
        val currentAvailability = gateway.state.value.availability
        if (currentAvailability == OnDeviceAiAvailability.UNAVAILABLE) return

        val conversationKey = inboxConversationKey(captured.app, captured.conversation)
        val matchKey = InboxConversationNormalizer.matchKey(captured.app, captured.conversation)
        localSummaryJobs.remove(matchKey)?.cancel()
        localSummaryJobs[matchKey] = scope.launch {
            try {
                delay(OnDeviceSummaryPolicy.DEBOUNCE_MS)
                if (!connected || !onDeviceOfflineAiEnabled) return@launch

                val availability = if (gateway.state.value.availability == OnDeviceAiAvailability.UNKNOWN) {
                    gateway.refreshStatus()
                } else {
                    gateway.state.value.availability
                }
                if (availability != OnDeviceAiAvailability.AVAILABLE) return@launch

                val items = localNotices.conversationItems(conversationKey)
                    .filter { it.state == InboxItemState.OPEN && it.text.isNotBlank() }
                val newest = items.lastOrNull() ?: return@launch
                // If the PC came back online during debounce and reconciled the newest
                // message, skip local inference so the richer PC analysis wins.
                if (!newest.isLocalNotice()) return@launch
                if (isSilencedCapture(captured)) return@launch

                val signature = OnDeviceSummaryPolicy.conversationSignature(items)
                if (!OnDeviceSummaryPolicy.shouldSummarizeOffline(
                        enabled = onDeviceOfflineAiEnabled,
                        availability = availability,
                        messages = items,
                        lastAnalyzedSignature = lastLocalSummarySignature[matchKey],
                    )
                ) {
                    return@launch
                }

                val isChat = InboxAlertPolicy.isChatMessage(newest)
                val appLabel = InboxApp.displayLabel(newest.appLabel, newest.app)
                val result = gateway.analyzeConversation(
                    conversation = newest.conversation,
                    appLabel = appLabel,
                    isGroup = items.any { it.isGroup },
                    isChat = isChat,
                    messages = items,
                ) ?: return@launch

                ensureActive()
                val updated = localNotices.applyLocalAnalysis(
                    itemId = newest.id,
                    summary = result.summary,
                    importance = result.importance,
                    suggestedReply = result.suggestedReply,
                )
                if (updated != null) {
                    if (lastLocalSummarySignature.size > MAX_LOCAL_SUMMARY_SIGNATURES) {
                        lastLocalSummarySignature.clear()
                    }
                    lastLocalSummarySignature[matchKey] = signature
                    InboxAlertHost.showSaved(updated) { item -> isSilencedItem(item) }
                    if (androidAutoAlertsEnabled && CarConnectionMonitor.isCarConnected.value && result.summary.isNotBlank()) {
                        CarMessagingBridge.postAlertCard(
                            context = applicationContext,
                            conversationKey = conversationKey,
                            senderLabel = newest.sender.ifBlank { newest.conversation },
                            appLabel = appLabel,
                            messageText = result.summary,
                            canReply = ReplyActionRegistry.has(conversationKey),
                            isGroup = items.any { it.isGroup },
                            conversationTitle = newest.conversation,
                            alertUser = false,
                        )
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "local on-device summary failed: ${error.javaClass.simpleName}")
            } finally {
                coroutineContext[Job]?.let { localSummaryJobs.remove(matchKey, it) }
            }
        }
    }

    /**
     * PackageManager label for display. A failing lookup stays empty and the
     * item falls back to the preset label or the app id. Labels are app names,
     * never message content.
     */
    private fun appLabelOf(packageName: String): String {
        appLabels[packageName]?.let { return it }
        val label = try {
            val manager = packageManager
            @Suppress("DEPRECATION")
            manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
        } catch (e: Exception) {
            ""
        }
        appLabels[packageName] = label
        return label
    }

    private fun CapturedMessage.withPackageLabel(): CapturedMessage =
        if (appLabel.isNotBlank()) this else copy(appLabel = appLabelOf(packageName))

    /**
     * agent direct actions T3: remember the chat title for the `contacts` and
     * `message` commands. Mail subjects are not contact names, so mail presets
     * are skipped. Never throws into the listener.
     */
    private fun recordChatTitle(captured: CapturedMessage) {
        if (InboxApp.fromId(captured.app)?.isMail == true) return
        runCatching { chatTitles.record(captured.app, captured.conversation) }
    }

    // --- Active-notification scan and retry drain (inbox capture fix T1) ---

    override fun isCaptureConnected(): Boolean = connected

    /**
     * Reads every notification currently in the shade, captures them through
     * the same parser + reply-action + session path as live posts, then drains
     * the retry queue. The system calls the scan on connect; Ajustes calls it
     * on demand.
     */
    override suspend fun scanActiveNow(): InboxScanResult {
        if (!connected) return InboxScanResult.NotConnected
        val followed = SettingsProvider.repository.inboxSettings.first().followedApps
        followedApps = followed
        val pairs = snapshotActiveNotifications()
        val sbnByKey = pairs.associate { it.second.key to it.first }
        val snapshotByKey = pairs.associate { it.second.key to it.second }
        val captured = InboxActiveScan.select(pairs.map { it.second }, followed)

        // The content-intent cache covers every active notification, including
        // children the upload selection skips; the summary check is inside.
        for ((sbn, snapshot) in pairs) {
            // Finance ledger (S2): the connect-time scan is the only way a
            // bank notification posted while IDUPI was not listening is seen.
            captureFinance(snapshot)
            cacheContentIntent(
                sbn,
                snapshot,
                NotificationParser.parse(snapshot, followed)?.withPackageLabel(),
            )
        }

        var sent = 0
        var uploadDeferred = false
        val messages = captured.map { raw ->
            val parsed = raw.withPackageLabel()
            recordChatTitle(parsed)
            // inbox-management T4 / B3: the same silence, promotion and VIP
            // rules as a live post.
            val sbn = sbnByKey[parsed.notificationKey]
            val snapshot = snapshotByKey[parsed.notificationKey]
                ?: NotificationSnapshot(parsed.packageName, parsed.notificationKey, 0L)
            val facts = shadeFacts(parsed, snapshot)
            val message = parsed.copy(
                digestOnly = InboxSilencePolicy.digestOnly(parsed.fromOwner, facts.silenced),
                promotion = facts.promotion,
            )
            pendingHandled.remove(message.notificationKey)?.cancel()
            if (message.notificationKey.isNotBlank()) {
                sbn?.let { posted -> registerReplyAction(posted, message) }
            }
            InboxSession.remember(message)
            InboxCaptureDiagnostics.onCaptured(message.app)
            if (message.notificationKey.isNotBlank()) {
                latestTextByKey[message.notificationKey] = message.text
            }
            presentLocally(message, sbn?.groupKey, facts = facts)
            message
        }
        for (message in messages) {
            val outcome = upload(message)
            when (outcome) {
                InboxUploadOutcome.ACCEPTED -> sent++
                InboxUploadOutcome.QUEUED -> uploadDeferred = true
                InboxUploadOutcome.DISCARDED -> Unit
            }
        }
        InboxCaptureDiagnostics.onScanCompleted(captured.size)
        // A deferred upload just proved the PC is unreachable (or unconfigured):
        // draining immediately would spend another timeout on the same
        // condition. The queue waits for the next tick or connect.
        if (!uploadDeferred) sent += drainRetries()
        return InboxScanResult.Completed(captured = captured.size, sent = sent)
    }

    /**
     * `activeNotifications` is a binder call that throws SecurityException when
     * access was revoked mid-run. One unreadable notification must not abort the
     * whole scan, so each snapshot is built defensively.
     */
    private fun snapshotActiveNotifications():
        List<Pair<StatusBarNotification, NotificationSnapshot>> {
        val active = try {
            activeNotifications
        } catch (e: SecurityException) {
            return emptyList()
        } catch (e: Exception) {
            return emptyList()
        } ?: return emptyList()

        val pairs = ArrayList<Pair<StatusBarNotification, NotificationSnapshot>>(active.size)
        for (sbn in active) {
            val posted = sbn ?: continue
            val snapshot = try {
                snapshotOf(posted)
            } catch (e: Exception) {
                continue
            }
            pairs.add(posted to snapshot)
        }
        return pairs
    }

    /**
     * The active notification's content intent for [conversationKey], used by
     * the open-alert path after a process restart: the process-local session is
     * empty but the notification is still in the shade. The parser is the same
     * one the capture uses, and the item's app is added to the follow set so an
     * unfollowed conversation can still be opened.
     */
    internal fun activeContentIntentForConversation(conversationKey: String): PendingIntent? {
        val (app, conversation) = InboxConversationKeys.split(conversationKey) ?: return null
        return runCatching {
            snapshotActiveNotifications().firstNotNullOfOrNull { (sbn, snapshot) ->
                val captured = NotificationParser.parse(snapshot, followedApps + app)
                    ?: return@firstNotNullOfOrNull null
                if (captured.app == app && captured.conversation == conversation) {
                    sbn.notification?.contentIntent
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    /** The connect-time scan must never crash the listener (Android disables it). */
    private suspend fun runInitialScan() {
        try {
            scanActiveNow()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "initial inbox scan failed: ${e.javaClass.simpleName}")
        }
    }

    // --- Reminders and template auto-reply (phone-inbox T4) ---

    private fun startReminderLoop() {
        if (reminderJob?.isActive == true) return
        reminderJob = scope.launch {
            while (isActive) {
                delay(REMINDER_TICK_MS)
                try {
                    // The PC may have come back since the last failed upload.
                    drainRetries()
                    runReminderTick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The server may be off; the next tick retries. No content logged.
                    Log.w(TAG, "inbox reminder tick failed: ${e.javaClass.simpleName}")
                }
            }
        }
    }

    private fun stopReminderLoop() {
        reminderJob?.cancel()
        reminderJob = null
        enrichmentPollJob?.cancel()
        enrichmentPollJob = null
    }

    /**
     * Fast follow-up polls right after an upload so the bubble updates shortly
     * after the server's 15 s stack debounce and AI run finish, instead of
     * waiting a full 60 s reminder tick.
     */
    private fun scheduleEnrichmentPoll() {
        if (!connected) return
        enrichmentPollJob?.cancel()
        enrichmentPollJob = scope.launch {
            for (waitMs in ENRICHMENT_POLL_DELAYS_MS) {
                delay(waitMs)
                if (!connected) return@launch
                try {
                    runReminderTick()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "enrichment poll failed: ${e.javaClass.simpleName}")
                }
                val hasAnalyzing = localNotices.state.value?.items?.any {
                    it.state == InboxItemState.OPEN && it.status == InboxItemStatus.ANALYZING
                } == true
                if (!hasAnalyzing) return@launch
            }
        }
    }

    /**
     * One policy pass: read the items, announce freshly analyzed important
     * messages once, then apply the reminder/auto-reply decisions.
     */
    private suspend fun runReminderTick() {
        if (!ensureClientConfigured()) return
        val settings = SettingsProvider.repository.inboxSettings.first()
        val fetched = IduPiClientProvider.client.getInboxItems(LIST_LIMIT)
        val local = localNotices.reconcileSafely(fetched)
        local?.let { state -> InboxAlertHost.showSaved(state) { item -> isSilencedItem(item) } }
        val items = withLocalPromotion(
            if (local == null) fetched else fetched.filterNot(local::isDismissed),
            local,
        )
        val now = System.currentTimeMillis()

        // alert-actions T2: keep the local owner-turn proof in step with the
        // server interaction even when Alertas is not open.
        items.forEach(AlertInteractionTurns::observe)
        pruneReminderState(items)
        InboxAlertHost.retainOpen(items)
        notifyNewlyReady(items, settings)
        drainOpenedChats(items, now)
        handleCurrentForegroundChat(items, now)
        offerAwaitingSuggestions(fetched, now)
        executeActions(items, settings, now)
    }

    private suspend fun executeActions(
        items: List<InboxItem>,
        settings: InboxSettings,
        nowMillis: Long
    ) {
        val itemsById = items.associateBy { it.id }
        val actions = InboxReminderPolicy.decide(
            items = items,
            settings = settings,
            nowMillis = nowMillis,
            stateFor = { id ->
                reminderStates[id]?.toPolicyState() ?: InboxReminderPolicy.ItemState()
            },
            hasLiveReplyAction = ReplyActionRegistry::has,
            isSilenced = { item -> isSilencedItem(item) }
        )

        fun openItem(id: String): InboxItem? =
            itemsById[id]?.takeUnless { localNotices.state.value?.isDismissed(it) == true }
        for (action in actions) {
            when (action) {
                is InboxReminderPolicy.Action.Remind -> {
                    val item = openItem(action.itemId) ?: continue
                    InboxAlertHost.offer(listOf(item))
                    reminderState(action.itemId).lastRemindedAtMillis = nowMillis
                }
                is InboxReminderPolicy.Action.AutoReply -> {
                    val item = openItem(action.itemId) ?: continue
                    sendAutoReply(item, action.text)
                }
            }
        }
    }

    /**
     * Sends the owner's fixed template through the notification's own reply
     * action. On success the server item becomes `auto_replied`; on failure the
     * item keeps being reminded (the registry already dropped a dead action, so
     * the next ticks simply stop trying to send).
     */
    private suspend fun sendAutoReply(item: InboxItem, text: String) {
        val conversationKey = inboxConversationKey(item.app, item.conversation)
        if (!ReplyActionRegistry.send(this, conversationKey, text)) {
            Log.i(TAG, "auto-reply not delivered (${item.app})")
            return
        }
        reminderState(item.id).autoReplyDone = true
        try {
            IduPiClientProvider.client.setInboxItemState(item.id, InboxItemState.AUTO_REPLIED)
            Log.i(TAG, "auto-replied ${item.app} item")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "auto-reply sent but state update failed: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Announces an important item once, when its analysis finishes, and feeds
     * the Navi bubble (notification-flow T3) from the same poll: the bubble is
     * one source, not a second poller.
     *
     * Items that were already `ready` before this listener process started are
     * not announced: only a status transition seen here, or an item this
     * process captured (it has an [InboxSession] entry), is "newly analyzed".
     */
    private fun notifyNewlyReady(items: List<InboxItem>, settings: InboxSettings) {
        val capturedItemIds = InboxSession.all().mapNotNull { it.itemId }.toSet()
        val previousById = items.associate { item ->
            item.id to observedStatuses.put(item.id, item.status)
        }
        // notification-flow T3: the bubble has its own level and includes chat
        // messages with a ready reply. Superseded members and repeated offers
        // are filtered by the policy and the host.
        val freshReady = items.filter { item ->
            if (item.status != InboxItemStatus.READY) return@filter false
            if (item.id in announcedBubbleAlerts) return@filter false
            val previousStatus = previousById[item.id]
            // A first-seen ready item was already ready before this process
            // unless the phone captured it here. A status change into ready
            // (analyzing/failed -> ready) is new for the bubble too.
            val isNewHere = (previousStatus != null && previousStatus != InboxItemStatus.READY) ||
                item.id in capturedItemIds
            isNewHere
        }
        val selected = InboxAlertPolicy.select(
            items = freshReady,
            level = settings.bubbleAlertLevel,
            alreadyAnnounced = announcedBubbleAlerts,
            // Polish round T1: a chat silenced inside IDUPI never pops.
            isSilenced = { item -> isSilencedItem(item) },
            isVip = { item -> isVipItem(item) }
        )
        if (selected.isNotEmpty()) {
            selected.forEach { announcedBubbleAlerts += it.id }
            InboxAlertHost.offer(selected)
        }
    }

    /**
     * B4: carry the phone's deterministic promotion flag onto the server
     * snapshot, so reminders and the bubble never alert for a message the
     * detector already classified as a promotion.
     */
    private fun withLocalPromotion(
        items: List<InboxItem>,
        local: InboxLocalNoticeState?,
    ): List<InboxItem> {
        val flagged = local?.items.orEmpty()
            .filter { it.promotion }
            .mapTo(mutableSetOf()) { it.noticeIdentity() }
        if (flagged.isEmpty()) return items
        return items.map { item ->
            if (!item.promotion && item.noticeIdentity() in flagged) {
                item.copy(promotion = true)
            } else {
                item
            }
        }
    }

    /** Keeps the process-local maps bounded by the items still on the server list. */    private fun pruneReminderState(items: List<InboxItem>) {
        val ids = items.mapTo(mutableSetOf()) { it.id }
        reminderStates.keys.retainAll(ids)
        observedStatuses.keys.retainAll(ids)
        announcedBubbleAlerts.retainAll(ids)
    }

    private fun reminderState(itemId: String): ReminderState =
        reminderStates.getOrPut(itemId) { ReminderState() }

    private class ReminderState(
        var lastRemindedAtMillis: Long? = null,
        var autoReplyDone: Boolean = false,
    ) {
        fun toPolicyState(): InboxReminderPolicy.ItemState =
            InboxReminderPolicy.ItemState(lastRemindedAtMillis, autoReplyDone)
    }

    /**
     * Turns the Android notification into the plain snapshot the parser takes.
     * MessagingStyle is where the per-message sender and the group name live;
     * mail apps put the sender in the title and subject + snippet in bigText.
     */
    private fun snapshotOf(sbn: StatusBarNotification): NotificationSnapshot {
        val notification = sbn.notification
        val extras = notification?.extras
        val style = runCatching {
            notification?.let {
                NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(it)
            }
        }.getOrNull()

        val user = runCatching { style?.user }.getOrNull()
        val lines = style?.messages?.map { message ->
            val person = runCatching { message.person }.getOrNull()
            val sender = person?.name ?: message.sender
            MessagingLine(
                sender = sender?.toString(),
                text = message.text?.toString(),
                isFromUser = samePerson(person, user),
            )
        }.orEmpty()

        return NotificationSnapshot(
            packageName = sbn.packageName ?: "",
            key = sbn.key ?: "",
            postTime = sbn.postTime,
            isOngoing = sbn.isOngoing,
            isForegroundService = (((notification?.flags ?: 0) and
                Notification.FLAG_FOREGROUND_SERVICE) != 0),
            isGroupSummary = ((notification?.flags ?: 0) and Notification.FLAG_GROUP_SUMMARY) != 0,
            category = notification?.category,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            conversationTitle = (
                style?.conversationTitle
                    ?: extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
                )?.toString(),
            selfName = user?.name?.toString(),
            isGroup = style?.isGroupConversation == true,
            messagingLines = lines
        )
    }

    /** T10: the message's Person is the style user (key, uri or name). */
    private fun samePerson(person: Person?, user: Person?): Boolean {
        if (person == null || user == null) return false
        val personKey = person.key
        val userKey = user.key
        if (!personKey.isNullOrBlank() && !userKey.isNullOrBlank()) return personKey == userKey
        val personUri = person.uri
        val userUri = user.uri
        if (!personUri.isNullOrBlank() && !userUri.isNullOrBlank()) return personUri == userUri
        val personName = person.name?.toString()?.trim().orEmpty()
        val userName = user.name?.toString()?.trim().orEmpty()
        return personName.isNotEmpty() && personName.equals(userName, ignoreCase = true)
    }

    /**
     * Caches the notification's own content intent for its conversation before
     * the shade policy can clear it (alert actions follow-up).
     *
     * Runs before the upload decision, so a child the capture path will not
     * upload (blank text, aggregation row, unfollowed now) still supplies the
     * conversation's latest intent. A group summary is explicitly refused: its
     * intent opens the app home, not the chat. [parsed] is the captured message
     * when there is one; otherwise the same pure conversation derivation and
     * the process-local session resolve the key.
     */
    private fun cacheContentIntent(
        sbn: StatusBarNotification,
        snapshot: NotificationSnapshot,
        parsed: CapturedMessage?,
    ) {
        if (snapshot.isGroupSummary) return
        val conversationKey = parsed?.let { inboxConversationKey(it.app, it.conversation) }
            ?: NotificationParser.conversationOf(snapshot, followedApps)
                ?.let { (app, conversation) -> inboxConversationKey(app, conversation) }
            ?: InboxSession.find(snapshot.key)?.conversationKey
            ?: return
        ContentIntentRegistry.register(
            conversationKey = conversationKey,
            notificationKey = snapshot.key,
            contentIntent = sbn.notification?.contentIntent,
            packageName = snapshot.packageName,
            postTimeMillis = snapshot.postTime,
            isGroupSummary = snapshot.isGroupSummary,
        )
    }

    /**
     * Keeps the first action that actually carries a
     * [android.app.RemoteInput] (the "reply" action), keyed by conversation.
     * Mark-as-read and other actions have no RemoteInput and are ignored.
     */
    private fun registerReplyAction(sbn: StatusBarNotification, captured: CapturedMessage) {
        val conversationKey = inboxConversationKey(captured.app, captured.conversation)
        val actions = sbn.notification?.actions ?: return
        for (action in actions) {
            val remoteInput = action.remoteInputs?.firstOrNull() ?: continue
            val actionIntent = action.actionIntent ?: continue
            ReplyActionRegistry.register(
                conversationKey,
                RemoteInputReplyAction(actionIntent, remoteInput)
            )
            return
        }
    }

    /**
     * Uploads one capture. A failure persists the capture for retry instead of
     * dropping it; a permanent 4xx rejection is not retried because the PC
     * understood and refused it.
     */
    private suspend fun upload(captured: CapturedMessage): InboxUploadOutcome {
        // T10: the owner's own line is a style sample, not an inbox item.
        if (captured.fromOwner) return uploadOwnerSample(captured)
        try {
            if (!localNotices.canUpload(captured)) {
                forgetStagedRetry(captured)
                return InboxUploadOutcome.DISCARDED
            }
            val settings = SettingsProvider.repository.inboxSettings.first()
            if (captured.app !in settings.followedApps) {
                // The owner stopped following the app after the notification
                // appeared (or the collector had not seen a just-saved change).
                ReplyActionRegistry.drop(inboxConversationKey(captured.app, captured.conversation))
                InboxSession.remove(captured.notificationKey)
                return InboxUploadOutcome.DISCARDED
            }
            if (!ensureClientConfigured()) {
                // No PC configured yet: keep the capture for when one is.
                enqueueRetry(captured)
                return InboxUploadOutcome.QUEUED
            }

            val item = IduPiClientProvider.client.postInboxMessage(
                captured.toRequest(vipContext(settings)),
            )
            localNotices.reconcileSafely(listOf(item))?.let {
                InboxAlertHost.showSaved(it) { item -> isSilencedItem(item) }
            }
            forgetStagedRetry(captured)
            InboxSession.attachItemId(captured.notificationKey, item.id)
            InboxCaptureDiagnostics.onUploadSucceeded()
            return InboxUploadOutcome.ACCEPTED
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val status = InboxUploadRules.statusCodeOf(e)
            Log.w(TAG, "inbox upload failed (${captured.app}): ${e.javaClass.simpleName}")
            InboxCaptureDiagnostics.onUploadFailed(e.javaClass.simpleName)
            if (InboxUploadRules.isPermanentRejection(status)) {
                forgetStagedRetry(captured)
                return InboxUploadOutcome.DISCARDED
            }
            enqueueRetry(captured)
            return InboxUploadOutcome.QUEUED
        }
    }

    /**
     * T10: posts the owner's own MessagingStyle line as a style sample under
     * the real conversation. No item is created and no retry entry is made; a
     * failed sample keeps the notification and is retried by the next update.
     */
    private suspend fun uploadOwnerSample(captured: CapturedMessage): InboxUploadOutcome {
        return try {
            if (!ensureClientConfigured()) return InboxUploadOutcome.QUEUED
            val sent = InboxStyleSamples.sendNow(
                context = this,
                app = captured.app,
                conversation = captured.conversation,
                text = captured.text,
                sentAt = captured.postedAt,
                source = InboxStyleSamples.SOURCE_NOTIFICATION,
            )
            if (sent) {
                InboxUploadOutcome.ACCEPTED
            } else {
                Log.i(TAG, "owner style sample not delivered (${captured.app})")
                InboxUploadOutcome.QUEUED
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "owner style sample failed (${captured.app}): ${e.javaClass.simpleName}")
            InboxUploadOutcome.QUEUED
        }
    }

    /** Stage before removing the original; a stopped process can still upload on restart. */
    private suspend fun enqueueRetry(captured: CapturedMessage): Boolean =
        try {
            val entries = retryRepository.enqueue(captured)
            InboxCaptureDiagnostics.onPendingCount(entries.size)
            entries.any { it.notificationKey == captured.notificationKey && it.text == captured.text }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not persist inbox retry: ${e.javaClass.simpleName}")
            false
        }

    private suspend fun forgetStagedRetry(captured: CapturedMessage) {
        try {
            val remaining = retryRepository.remove(PendingInboxUpload.from(captured, 0))
            InboxCaptureDiagnostics.onPendingCount(remaining.size)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not remove an inbox retry: ${e.javaClass.simpleName}")
        }
    }

    /**
     * Sends queued captures in arrival order. The server accepting them or
     * rejecting them permanently removes the entry; a transient failure stops
     * the batch and waits for the next tick instead of hammering a dead PC.
     *
     * @return how many queued uploads the PC accepted.
     */
    private suspend fun drainRetries(): Int {
        if (!drainMutex.tryLock()) return 0
        try {
            if (!ensureClientConfigured()) {
                InboxCaptureDiagnostics.onPendingCount(retryRepository.size())
                return 0
            }
            val settings = SettingsProvider.repository.inboxSettings.first()
            val batch = retryRepository.selectBatch()
            var sent = 0
            for (entry in batch) {
                try {
                    if (!localNotices.canUpload(entry)) {
                        retryRepository.remove(entry)
                        continue
                    }
                    val item = IduPiClientProvider.client.postInboxMessage(
                        entry.toRequest(vipContext(settings)),
                    )
                    localNotices.reconcileSafely(listOf(item))?.let {
                        InboxAlertHost.showSaved(it) { item -> isSilencedItem(item) }
                    }
                    if (entry.notificationKey.isNotBlank()) {
                        InboxSession.attachItemId(entry.notificationKey, item.id)
                    }
                    retryRepository.remove(entry)
                    InboxCaptureDiagnostics.onUploadSucceeded()
                    sent++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val status = InboxUploadRules.statusCodeOf(e)
                    Log.w(TAG, "inbox retry failed (${entry.app}): ${e.javaClass.simpleName}")
                    InboxCaptureDiagnostics.onUploadFailed(e.javaClass.simpleName)
                    if (InboxUploadRules.isPermanentRejection(status)) {
                        retryRepository.remove(entry)
                        continue
                    }
                    break
                }
            }
            InboxCaptureDiagnostics.onPendingCount(retryRepository.size())
            return sent
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "inbox retry drain failed: ${e.javaClass.simpleName}")
            return 0
        } finally {
            drainMutex.unlock()
        }
    }

    /**
     * Marks the conversation's open server items handled. The server has no
     * bulk endpoint, so this lists the recent items and transitions only the
     * ones that still belong to this app + conversation and are open: a reply
     * T4 already sent is `replied`/`auto_replied` and stays that way.
     */
    /**
     * T8/T9: closes the whole open stack of a conversation with the bulk
     * conversation route, removes it from the bubble and Alertas, and offers
     * the suggested reply when the owner is in the chat. If the analysis is
     * still running, the suggestion is offered on a later tick.
     */
    private suspend fun markConversationHandled(
        entry: InboxSession.Entry,
        offerSuggestion: Boolean,
    ) {
        dismissLocalConversation(entry.conversationKey)
        try {
            if (!ensureClientConfigured()) return
            val items = IduPiClientProvider.client.getInboxItems(LIST_LIMIT)
            closeConversationForSelfOpen(
                app = entry.app,
                conversation = entry.conversation,
                items = items,
                offerSuggestion = offerSuggestion,
                nowMillis = System.currentTimeMillis(),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not close ${entry.app} conversation: ${e.javaClass.simpleName}")
        } finally {
            // The notification is gone either way; T4 must stop reminding for
            // this conversation and re-read the server state on its own.
            InboxSession.removeConversation(entry.conversationKey)
        }
    }

    /** T9: the owner opened a chat outside IDUPI (accessibility header). */
    private fun onSelfOpened(chat: InboxSelfOpenHost.OpenedChat) {
        scope.launch {
            dismissLocalConversation(inboxConversationKey(chat.app, chat.conversation))
            try {
                if (!ensureClientConfigured()) return@launch
                val items = IduPiClientProvider.client.getInboxItems(LIST_LIMIT)
                closeConversationForSelfOpen(
                    app = chat.app,
                    conversation = chat.conversation,
                    items = items,
                    offerSuggestion = true,
                    nowMillis = System.currentTimeMillis(),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "self-opened chat handling failed: ${e.javaClass.simpleName}")
            }
        }
    }

    /** T9: markers seen while no listener was attached. */
    private suspend fun drainOpenedChats(items: List<InboxItem>, nowMillis: Long) {
        val opened = InboxSelfOpenHost.take()
        if (opened.isEmpty()) return
        opened.forEach { chat ->
            closeConversationForSelfOpen(
                app = chat.app,
                conversation = chat.conversation,
                items = items,
                offerSuggestion = true,
                nowMillis = nowMillis,
            )
        }
    }

    /**
     * T9 fallback for an alert that arrived while the owner was already inside
     * the chat: the accessibility header is still that conversation.
     */
    private suspend fun handleCurrentForegroundChat(items: List<InboxItem>, nowMillis: Long) {
        val chat = ForegroundAppTracker.currentChat() ?: return
        val hasOpen = items.any {
            it.app == chat.app &&
                it.conversation == chat.conversation &&
                it.state == InboxItemState.OPEN
        }
        if (!hasOpen) return
        closeConversationForSelfOpen(
            app = chat.app,
            conversation = chat.conversation,
            items = items,
            offerSuggestion = true,
            nowMillis = nowMillis,
        )
    }

    private suspend fun closeConversationForSelfOpen(
        app: String,
        conversation: String,
        items: List<InboxItem>,
        offerSuggestion: Boolean,
        nowMillis: Long,
    ) {
        val sameConversation = items.filter { it.app == app && it.conversation == conversation }
        if (sameConversation.none { it.state == InboxItemState.OPEN }) return
        val key = inboxConversationKey(app, conversation)
        // T8: everything leaves the bubble and Alertas right away, before the
        // PC confirms the bulk close.
        InboxConversationClosures.publish(key)
        InboxAlertHost.removeConversation(key)
        dismissLocalConversation(key, sameConversation)
        try {
            IduPiClientProvider.client.setInboxConversationState(
                app,
                conversation,
                InboxItemState.HANDLED
            )
            Log.i(TAG, "closed $app conversation after the owner opened it")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not close $app conversation: ${e.javaClass.simpleName}")
        }
        if (!offerSuggestion) return
        val suggestion = ReadySuggestionPolicy.newest(sameConversation, app, conversation)
        if (suggestion != null) {
            offerSelfOpenSuggestion(
                app = app,
                conversation = conversation,
                packageName = suggestion.packageName,
                text = suggestion.stackSuggestedReply,
            )
            return
        }
        if (sameConversation.any { it.status == InboxItemStatus.ANALYZING }) {
            awaitingSuggestions[key] = AwaitingSuggestion(
                app = app,
                conversation = conversation,
                packageName = InboxApp.fromId(app)?.packageName.orEmpty(),
                deadlineMillis = nowMillis + SELF_OPEN_WAIT_MILLIS,
            )
        }
    }

    private suspend fun dismissLocalConversation(key: String, observed: List<InboxItem> = emptyList()) {
        try {
            localNotices.dismiss(localNotices.conversationItems(key) + observed)
            CarMessagingBridge.cancelNotification(applicationContext, CarMessagingBridge.alertNotificationId(key))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "could not dismiss local conversation: ${error.javaClass.simpleName}")
        }
    }

    /** T9: the analysis finished after the owner opened the chat. */
    private fun offerAwaitingSuggestions(items: List<InboxItem>, nowMillis: Long) {
        for ((key, awaiting) in awaitingSuggestions) {
            if (nowMillis > awaiting.deadlineMillis) {
                awaitingSuggestions.remove(key, awaiting)
                continue
            }
            val suggestion = ReadySuggestionPolicy.newest(
                items,
                awaiting.app,
                awaiting.conversation,
            )
            if (suggestion == null) continue
            offerSelfOpenSuggestion(
                app = awaiting.app,
                conversation = awaiting.conversation,
                packageName = suggestion.packageName.ifBlank { awaiting.packageName },
                text = suggestion.stackSuggestedReply,
            )
            awaitingSuggestions.remove(key, awaiting)
        }
    }

    private fun offerSelfOpenSuggestion(
        app: String,
        conversation: String,
        packageName: String,
        text: String,
    ) {
        if (text.isBlank()) return
        SuggestionBubbleHost.offer(
            text = text,
            packageName = packageName.ifBlank { InboxApp.fromId(app)?.packageName.orEmpty() },
            app = app,
            conversation = conversation,
        )
        Log.i(TAG, "suggested reply offered after the owner opened a chat ($app)")
    }

    private fun ensureClientConfigured(): Boolean {
        clientConfigured = clientConfigured || IduPiClientProvider.configureFromStorage(this)
        return clientConfigured
    }

    companion object {
        private const val TAG = "InboxListener"

        /** Recent items inspected when resolving a conversation's open ones. */
        private const val LIST_LIMIT = 50

        /** How often the reminder/auto-reply policy runs while connected. */
        private const val REMINDER_TICK_MS = 60_000L

        /** Fast follow-up cadence after uploads while stack analysis is running. */
        private val ENRICHMENT_POLL_DELAYS_MS = longArrayOf(18_000L, 14_000L, 18_000L)

        /** Short TTL for sibling child keys cancelled concurrently inside one group. */
        private const val CANCEL_CACHE_MS = 10_000L

        /** T9: wait this long for an analysis that was still running. */
        private const val SELF_OPEN_WAIT_MILLIS = 5 * 60_000L

        /** Bounded dedupe map for on-device offline summaries. */
        private const val MAX_LOCAL_SUMMARY_SIGNATURES = 200

        /** Cap on VIP names sent as classifier context (B5). */
        private const val MAX_VIP_CONTEXT = 20
    }
}

/** The wire request for a captured notification; also used by retry drains. */
private fun CapturedMessage.toRequest(vipContext: List<String> = emptyList()): InboxMessageRequest = InboxMessageRequest(
    app = app,
    appLabel = appLabel,
    packageName = packageName,
    sender = sender,
    conversation = conversation,
    text = text,
    postedAt = postedAt,
    notificationKey = notificationKey,
    digestOnly = digestOnly,
    isGroup = isGroup,
    vipContext = vipContext,
)
