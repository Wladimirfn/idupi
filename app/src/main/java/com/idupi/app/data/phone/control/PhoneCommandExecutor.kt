package com.idupi.app.data.phone.control

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.inbox.AlertOpener
import com.idupi.app.data.inbox.ContentIntentRegistry
import com.idupi.app.data.inbox.InboxConversationKeys
import com.idupi.app.data.inbox.InboxSession
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.inbox.chat.ChatTitleStore
import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.phone.ActiveWindowPackage
import com.idupi.app.data.phone.PhoneStatusReporting
import com.idupi.app.data.phone.contacts.AndroidContacts
import com.idupi.app.data.phone.contacts.ContactCandidate
import com.idupi.app.data.phone.contacts.ContactLines
import com.idupi.app.data.phone.contacts.ContactMatcher
import com.idupi.app.data.phone.approval.ApprovalGate
import com.idupi.app.data.phone.approval.ApprovalGateResult
import com.idupi.app.data.phone.approval.ApprovalLedger
import com.idupi.app.data.phone.guardian.GuardianLevel
import com.idupi.app.data.phone.guardian.GuardianReport
import com.idupi.app.data.phone.guardian.GuardianRunner
import com.idupi.app.data.phone.guardian.GuardianScheduler
import com.idupi.app.data.phone.guardian.GuardianSource
import com.idupi.app.data.phone.guardian.GuardianStore
import com.idupi.app.data.phone.guardian.commandText
import com.idupi.app.data.phone.guardian.guardianListText
import com.idupi.app.data.phone.media.AndroidPhoneMedia
import com.idupi.app.data.phone.media.MediaPermissions
import com.idupi.app.data.phone.media.PhoneMediaFilter
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanRepository
import com.idupi.app.data.lan.care.CareCatalog
import com.idupi.app.data.lan.care.CareResult
import com.idupi.app.data.lan.wireName
import com.idupi.app.data.phone.shell.BatchStepOutcome
import com.idupi.app.data.phone.shell.BridgeResult
import com.idupi.app.data.phone.shell.BridgeUnavailableException
import com.idupi.app.data.phone.shell.PhoneBatchSummary
import com.idupi.app.data.phone.shell.PhoneScanCollector
import com.idupi.app.data.phone.shell.ShellBridgeAvailability
import com.idupi.app.data.phone.shell.ShellBridgeClient
import com.idupi.app.data.phone.shell.ShellBridgeRecovery
import com.idupi.app.data.phone.shell.ShellBridgeRecoveryPolicy
import com.idupi.app.data.phone.shell.ShellCommandRules
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.ShellRisk
import com.idupi.app.data.xiaomi.miio.XiaomiDeviceCommands
import com.idupi.app.data.xiaomi.miio.XiaomiPhoneBridge
import com.idupi.app.domain.model.InboxApp
import com.idupi.app.domain.model.InboxItem
import java.net.URLEncoder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.coroutines.resume

/**
 * Android glue for phone-agent T3: turns live accessibility windows into
 * [NodeSnapshot] trees and executes validated [PhoneCommand]s.
 *
 * Every helper returns a [CommandOutcome]; [execute] additionally catches
 * unexpected platform exceptions so a broken node never kills the service. The
 * service itself only talks to this class through [execute].
 */
class PhoneCommandExecutor(
    private val service: AccessibilityService,
    private val ledger: ApprovalLedger,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val reportStatusNow: suspend () -> Boolean = { PhoneStatusReporting.reportNow() },
    private val shellBridge: ShellBridgeClient = ShellBridgeClient.get(service),
    private val scanCollector: PhoneScanCollector = PhoneScanCollector(service),
) {

    /** Xiaomi devices (T2), built on first use so LAN commands stay untouched. */
    private val xiaomi: XiaomiDeviceCommands by lazy { XiaomiPhoneBridge.create(service) }
    private val systemControllerLazy = lazy { PhoneSystemController(service, shellBridge) }
    private val systemController: PhoneSystemController get() = systemControllerLazy.value
    private val phoneMedia: AndroidPhoneMedia by lazy {
        AndroidPhoneMedia(service.applicationContext)
    }

    fun destroy() {
        if (systemControllerLazy.isInitialized()) {
            systemControllerLazy.value.destroy()
        }
    }

    suspend fun execute(command: PhoneCommand): CommandOutcome = try {
        when (command) {
            is PhoneCommand.Screen -> screen()
            is PhoneCommand.Tap -> tap(command.target, longPress = false, approval = command.approval)
            is PhoneCommand.LongPress ->
                tap(command.target, longPress = true, approval = command.approval)
            is PhoneCommand.TypeText -> type(command.text, command.submit, command.approval)
            is PhoneCommand.Scroll -> scroll(command.direction)
            is PhoneCommand.Global -> global(command.action)
            is PhoneCommand.OpenApp -> open(command.app)
            is PhoneCommand.Settings -> settings(command.screen, command.packageName)
            is PhoneCommand.Reply -> reply(command)
            is PhoneCommand.Message -> message(command)
            is PhoneCommand.Contacts -> contacts(command)
            is PhoneCommand.OpenAlert -> openAlert(command)
            is PhoneCommand.Shell -> shell(command)
            is PhoneCommand.SystemControl -> systemControl(command)
            is PhoneCommand.Guardian -> guardian(command)
            is PhoneCommand.Devices -> devices(command)
            is PhoneCommand.Media -> media(command)
            is PhoneCommand.Wait -> {
                delay(command.millis.toLong())
                CommandOutcome.success()
            }
            is PhoneCommand.ReportStatus -> {
                if (reportStatusNow()) CommandOutcome.success()
                else CommandOutcome.failure("no se pudo reportar el estado")
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "command execution failed: ${error.javaClass.simpleName}")
        CommandOutcome.failure(INTERNAL_ERROR)
    }

    /**
     * Executes one strictly allowlisted, non-destructive command initiated
     * directly by the phone owner inside the offline floating bubble.
     *
     * Bypasses PC-origin approval gates ONLY for safe local hardware toggles,
     * read-only shell diagnostics, cache trimming, app launch, and navigation;
     * destructive or outbound commands are unconditionally refused.
     */
    suspend fun executeOwnerLocalCommand(command: PhoneCommand): CommandOutcome = try {
        when (command) {
            is PhoneCommand.SystemControl -> systemController.execute(command)
            is PhoneCommand.OpenApp -> open(command.app)
            is PhoneCommand.Global -> global(command.action)
            is PhoneCommand.Settings -> settings(command.screen, command.packageName)
            is PhoneCommand.Shell -> when (command.operation) {
                is ShellOperation.Info,
                ShellOperation.TrimCaches,
                -> executeShellOperation(command.operation)
                else -> CommandOutcome.failure("Esa operación de shell requiere confirmación con la PC.")
            }
            else -> CommandOutcome.failure("Esa acción no está permitida en modo offline.")
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Log.w(TAG, "local owner command failed: ${error.javaClass.simpleName}")
        CommandOutcome.failure(INTERNAL_ERROR)
    }

    // --- screen ---

    private fun screen(): CommandOutcome {
        val snapshots = liveRoots().map(::snapshot)
        val dump = ScreenDumpFormatter.format(snapshots)
        return CommandOutcome.success(buildJsonObject { put("text", dump) })
    }

    private fun liveRoots(): List<AccessibilityNodeInfo> {
        val ownPackage = service.packageName
        val windows = try {
            service.windows
        } catch (error: Exception) {
            Log.w(TAG, "could not read accessibility windows: ${error.javaClass.simpleName}")
            null
        }
        if (windows != null && windows.isNotEmpty()) {
            // phone-dashboard T7: IDUPI's own bubble panel is a focusable
            // accessibility overlay, so it can be the active window. Filtering
            // it out here is what keeps `screen` and every tap on the app the
            // owner actually wants to operate.
            val roots = windows.map { it.root }
            val refs = windows.mapIndexed { index, window ->
                PhoneWindowRef(
                    type = window.type,
                    packageName = roots[index]?.packageName?.toString(),
                    active = window.isActive,
                )
            }
            return PhoneWindowFilter.readIndices(refs, ownPackage)
                .mapNotNull { roots[it] }
        }
        // Rare: the service enumerated no windows. Keep the old single-root
        // path, but still refuse to read IDUPI's own panel.
        val active = service.rootInActiveWindow ?: return emptyList()
        val activeWindow = try {
            active.window
        } catch (error: Exception) {
            null
        }
        val ownPanel = activeWindow != null && PhoneWindowFilter.isOwnOverlay(
            activeWindow.type,
            active.packageName?.toString(),
            ownPackage,
        )
        return if (ownPanel) emptyList() else listOf(active)
    }

    private fun snapshot(node: AccessibilityNodeInfo): NodeSnapshot {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val children = (0 until node.childCount).mapNotNull { index ->
            node.getChild(index)?.let(::snapshot)
        }
        return NodeSnapshot(
            className = node.className?.toString().orEmpty(),
            text = node.text?.toString().orEmpty(),
            desc = node.contentDescription?.toString().orEmpty(),
            viewId = node.viewIdResourceName.orEmpty(),
            clickable = node.isClickable,
            editable = node.isEditable,
            password = node.isPassword,
            visible = node.isVisibleToUser,
            bounds = NodeBounds(rect.left, rect.top, rect.width(), rect.height()),
            children = children,
        )
    }

    // --- tap / long_press ---

    private suspend fun tap(
        target: NodeTarget,
        longPress: Boolean,
        approval: CommandApproval?,
    ): CommandOutcome {
        if (target is NodeTarget.Point) {
            val roots = liveRoots()
            val texts = if (roots.isEmpty()) {
                emptyList()
            } else {
                NodeMatcher.textsAtPoint(roots.map(::snapshot), target.x, target.y)
            }
            refusal(
                ApprovalGate.checkNode(
                    approval = approval,
                    nodeTexts = texts,
                    ledger = ledger,
                    nowMillis = nowMillis(),
                    commandTarget = commandTarget(target),
                )
            )?.let { return it }
            return dispatchTap(target.x.toFloat(), target.y.toFloat(), longPress)
        }

        val roots = liveRoots()
        if (roots.isEmpty()) return CommandOutcome.failure("no hay ventana activa")
        val snapshots = roots.map(::snapshot)

        return when (val match = NodeMatcher.find(snapshots, target)) {
            is NodeMatch.NotFound -> CommandOutcome.failure(match.reason)
            is NodeMatch.Found -> {
                val texts = buildList {
                    if (target is NodeTarget.Text) add(target.text)
                    addAll(NodeMatcher.textCandidates(match.node))
                }
                refusal(
                    ApprovalGate.checkNode(
                        approval = approval,
                        nodeTexts = texts,
                        ledger = ledger,
                        nowMillis = nowMillis(),
                        commandTarget = commandTarget(target),
                    )
                )?.let { return it }

                val live = findLiveNode(roots, match.node)
                val performed = when {
                    live == null -> false
                    longPress && live.isLongClickable ->
                        live.performAction(AccessibilityNodeInfo.ACTION_LONG_CLICK)
                    !longPress && live.isClickable ->
                        live.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    else -> false
                }
                if (performed) {
                    CommandOutcome.success()
                } else {
                    dispatchTap(
                        match.node.bounds.centerX.toFloat(),
                        match.node.bounds.centerY.toFloat(),
                        longPress,
                    )
                }
            }
        }
    }

    /**
     * Finds the live node behind a snapshot target. Bounds, class and (when
     * present) view id identify it; the snapshot tree and the live tree come
     * from the same read, so they agree.
     */
    private fun findLiveNode(
        roots: List<AccessibilityNodeInfo>,
        target: NodeSnapshot,
    ): AccessibilityNodeInfo? {
        roots.forEach { root ->
            findLiveNode(root, target)?.let { return it }
        }
        return null
    }

    private fun findLiveNode(
        node: AccessibilityNodeInfo,
        target: NodeSnapshot,
    ): AccessibilityNodeInfo? {
        val rect = Rect()
        node.getBoundsInScreen(rect)
        val sameBounds = rect.left == target.bounds.x &&
            rect.top == target.bounds.y &&
            rect.width() == target.bounds.width &&
            rect.height() == target.bounds.height
        val sameClass = node.className?.toString().orEmpty() == target.className
        val sameId = target.viewId.isEmpty() || node.viewIdResourceName == target.viewId
        if (sameBounds && sameClass && sameId && node.isVisibleToUser) return node

        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            findLiveNode(child, target)?.let { return it }
        }
        return null
    }

    private suspend fun dispatchTap(x: Float, y: Float, longPress: Boolean): CommandOutcome {
        val path = Path().apply { moveTo(x, y) }
        val duration = if (longPress) LONG_PRESS_MILLIS else TAP_MILLIS
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, duration))
            .build()
        return dispatchGesture(gesture)
    }

    private suspend fun dispatchGesture(gesture: GestureDescription): CommandOutcome =
        withTimeoutOrNull(GESTURE_TIMEOUT_MILLIS) {
            suspendCancellableCoroutine { continuation ->
                val callback = object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) continuation.resume(CommandOutcome.success())
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (continuation.isActive) {
                            continuation.resume(CommandOutcome.failure("gesto cancelado"))
                        }
                    }
                }
                val dispatched = service.dispatchGesture(gesture, callback, null)
                if (!dispatched && continuation.isActive) {
                    continuation.resume(CommandOutcome.failure("gesto rechazado"))
                }
            }
        } ?: CommandOutcome.failure("gesto sin respuesta")

    // --- type ---

    private suspend fun type(
        text: String,
        submit: Boolean,
        approval: CommandApproval?,
    ): CommandOutcome {
        if (submit) {
            refusal(ApprovalGate.checkSubmit(approval, ledger, nowMillis()))?.let { return it }
        }

        val root = service.rootInActiveWindow ?: return CommandOutcome.failure("no hay ventana activa")
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val editable = when {
            focused != null && focused.isEditable -> focused
            else -> firstEditable(focused ?: root) ?: firstEditable(root)
        } ?: return CommandOutcome.failure("no hay campo de texto activo")

        if (editable.isPassword) return CommandOutcome.failure(PASSWORD_FIELD)

        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        if (!editable.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)) {
            return CommandOutcome.failure("no se pudo escribir")
        }

        if (submit && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            // Action-key press through the IME. Older APIs have no equivalent
            // and the contract says to fall back to "no submit" there.
            editable.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        }
        return CommandOutcome.success()
    }

    private fun firstEditable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            firstEditable(child)?.let { return it }
        }
        return null
    }

    // --- scroll ---

    private suspend fun scroll(direction: ScrollDirection): CommandOutcome {
        val root = service.rootInActiveWindow
        val scrollable = root?.let(::firstScrollable)
        if (scrollable != null) {
            val action = when (direction) {
                ScrollDirection.UP, ScrollDirection.LEFT -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                ScrollDirection.DOWN, ScrollDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            }
            if (scrollable.performAction(action)) return CommandOutcome.success()
        }
        return swipe(direction)
    }

    private fun firstScrollable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isScrollable && node.isVisibleToUser) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            firstScrollable(child)?.let { return it }
        }
        return null
    }

    /**
     * Fallback when nothing is scrollable: a finger drag. The direction names
     * where the viewport moves, so the finger goes the opposite way (scroll
     * down means drag up), which is what a person does on the phone.
     */
    private suspend fun swipe(direction: ScrollDirection): CommandOutcome {
        val metrics = service.resources.displayMetrics
        val width = metrics.widthPixels.toFloat()
        val height = metrics.heightPixels.toFloat()
        if (width <= 0f || height <= 0f) return CommandOutcome.failure("pantalla no disponible")

        val path = Path()
        when (direction) {
            ScrollDirection.DOWN -> {
                path.moveTo(width / 2f, height * 0.8f)
                path.lineTo(width / 2f, height * 0.2f)
            }
            ScrollDirection.UP -> {
                path.moveTo(width / 2f, height * 0.2f)
                path.lineTo(width / 2f, height * 0.8f)
            }
            ScrollDirection.RIGHT -> {
                path.moveTo(width * 0.8f, height / 2f)
                path.lineTo(width * 0.2f, height / 2f)
            }
            ScrollDirection.LEFT -> {
                path.moveTo(width * 0.2f, height / 2f)
                path.lineTo(width * 0.8f, height / 2f)
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, SCROLL_MILLIS))
            .build()
        return dispatchGesture(gesture)
    }

    // --- global ---

    private fun global(action: GlobalAction): CommandOutcome {
        val globalAction = when (action) {
            GlobalAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalAction.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalAction.QUICK_SETTINGS -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    return CommandOutcome.failure("acción no disponible")
                }
                AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            }
        }
        return if (service.performGlobalAction(globalAction)) {
            CommandOutcome.success()
        } else {
            CommandOutcome.failure("la acción no se pudo ejecutar")
        }
    }

    // --- open ---

    private fun open(app: String): CommandOutcome {
        val packageManager = service.packageManager
        val launcherIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        @Suppress("DEPRECATION")
        val resolved = packageManager.queryIntentActivities(launcherIntent, 0)
        val apps = resolved
            .mapNotNull { info ->
                val packageName = info.activityInfo?.packageName ?: return@mapNotNull null
                LaunchableApp(
                    packageName = packageName,
                    label = info.loadLabel(packageManager).toString(),
                )
            }
            .distinctBy { it.packageName }

        val match = AppResolver.resolve(app, apps)
            ?: return CommandOutcome.failure("app no encontrada")
        val launchIntent = packageManager.getLaunchIntentForPackage(match.packageName)
            ?: return CommandOutcome.failure("app sin pantalla de inicio")
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            service.startActivity(launchIntent)
            CommandOutcome.success()
        } catch (error: Exception) {
            Log.w(TAG, "could not launch app: ${error.javaClass.simpleName}")
            CommandOutcome.failure("no se pudo abrir la app")
        }
    }

    // --- alerts (alert actions, T2) -----------------------------------------

    /**
     * Sends a reply through the notification's own reply action.
     *
     * The server's `conversationKey` may be the app's `app|conversation`, the
     * server's `app\u0000conversation`, a notification key or a bare
     * conversation name; [InboxConversationKeys] and [InboxSession] map it to
     * the live registry key. The optional `alertId` rebuilds the key from the
     * stored item when the wire key cannot be resolved. No live action means
     * "sin respuesta rápida", so the agent falls back to opening the app.
     */
    private suspend fun reply(command: PhoneCommand.Reply): CommandOutcome {
        when (val gate = ApprovalGate.checkReply(command.approval, ledger, nowMillis())) {
            is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
            ApprovalGateResult.Allowed -> Unit
        }
        val conversationKey = resolveReplyKey(command)
        if (conversationKey == null ||
            !ReplyActionRegistry.send(service, conversationKey, command.text)
        ) {
            return CommandOutcome.failure(NO_QUICK_REPLY)
        }
        return CommandOutcome.success(buildJsonObject { put("text", "Mensaje enviado.") })
    }

    private suspend fun resolveReplyKey(command: PhoneCommand.Reply): String? {
        val raw = command.conversationKey
        InboxConversationKeys.resolve(raw, ReplyActionRegistry.keys())?.let { return it }
        InboxSession.find(raw)?.conversationKey?.let { return it }
        val item = findAlert(command.alertId) ?: return null
        return inboxConversationKey(item.app, item.conversation)
    }

    // --- direct messages and contacts (agent direct actions, T3) -------------

    /** The fixed app mapping of the `message` contract. */
    private data class MessageApp(
        val wire: String,
        val packageName: String,
        val inboxAppId: String,
    )

    private val chatTitles: ChatTitleStore by lazy { ChatTitleStore(service) }

    private val androidContacts: AndroidContacts by lazy { AndroidContacts(service) }

    private fun messageApp(wire: String): MessageApp? = when (wire) {
        "whatsapp" -> MessageApp(wire, WHATSAPP_PACKAGE, InboxApp.WHATSAPP.id)
        "telegram" -> MessageApp(wire, "org.telegram.messenger", InboxApp.TELEGRAM.id)
        "messenger" -> MessageApp(wire, "com.facebook.orca", InboxApp.MESSENGER.id)
        "instagram" -> MessageApp(wire, "com.instagram.android", InboxApp.INSTAGRAM.id)
        "sms" -> {
            val defaultPackage = runCatching {
                Telephony.Sms.getDefaultSmsPackage(service)
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
            MessageApp(wire, defaultPackage, defaultPackage)
        }
        else -> null
    }

    /**
     * Resolves [PhoneCommand.Message.to] and sends [PhoneCommand.Message.text]
     * through the shortest path: a live notification reply action, WhatsApp's
     * phone link, or the app's own search UI. The command's own approval was
     * already consumed by the gate; the internal send tap is not a second
     * approval. Ambiguity is a failure, never a guess.
     */
    private suspend fun message(command: PhoneCommand.Message): CommandOutcome {
        when (val gate = ApprovalGate.checkReply(command.approval, ledger, nowMillis())) {
            is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
            ApprovalGateResult.Allowed -> Unit
        }
        val app = messageApp(command.app)
            ?: return CommandOutcome.failure("no path: app no disponible")
        val resolution = ContactMatcher.resolve(command.to, contactCandidates(app))
        val match = resolution.match
        if (match == null) {
            return if (resolution.ambiguous) {
                val names = resolution.candidates.joinToString(" | ") { it.name }
                CommandOutcome.failure("ambiguous: $names")
            } else {
                CommandOutcome.failure("not found")
            }
        }

        // 1) The live notification reply action: no UI at all.
        val replyKey = match.conversationKey?.takeIf { ReplyActionRegistry.has(it) }
        if (replyKey != null && ReplyActionRegistry.send(service, replyKey, command.text)) {
            Log.i(MESSAGE_TAG, "path=reply app=${app.wire}")
            return messageSent("reply", match.name)
        }

        // 2) WhatsApp link with a phone number from Contacts.
        if (app.wire == "whatsapp") {
            val phone = match.phoneNumber?.takeIf { it.isNotBlank() }
            if (phone != null && openWhatsAppLink(phone, command.text)) {
                Log.i(MESSAGE_TAG, "path=link app=${app.wire}")
                return messageSent("link", match.name)
            }
        }

        // 3) The app's own search routine, one already-approved routine.
        val searchFailure = sendViaSearch(app, match.name, command.text)
        if (searchFailure == null) {
            Log.i(MESSAGE_TAG, "path=search app=${app.wire}")
            return messageSent("search", match.name)
        }
        Log.i(MESSAGE_TAG, "path=none app=${app.wire} reason=$searchFailure")
        return CommandOutcome.failure("no path: $searchFailure")
    }

    private fun messageSent(path: String, name: String): CommandOutcome =
        CommandOutcome.success(buildJsonObject { put("text", "sent via $path to \"$name\"") })

    /** Chat titles of the app, its live reply keys, and every Android contact. */
    private fun contactCandidates(app: MessageApp): List<ContactCandidate> {
        val chats = chatTitles.records()
            .filter { it.app == app.inboxAppId }
            .map {
                ContactCandidate(
                    name = it.title,
                    sources = setOf(ContactMatcher.SOURCE_CHATS),
                    conversationKey = it.conversationKey,
                )
            }
        val live = ReplyActionRegistry.keys().mapNotNull { key ->
            val separator = key.indexOf('|')
            if (separator <= 0) return@mapNotNull null
            if (key.substring(0, separator) != app.inboxAppId) return@mapNotNull null
            val title = key.substring(separator + 1)
            if (title.isBlank()) return@mapNotNull null
            ContactCandidate(
                name = title,
                sources = setOf(ContactMatcher.SOURCE_CHATS),
                conversationKey = key,
            )
        }
        return chats + live + androidContacts.candidates()
    }

    /**
     * `https://api.whatsapp.com/send?phone=<digits>&text=<urlencoded>`, then
     * wait up to [LINK_CHAT_TIMEOUT_MS] for the chat and tap the send id. The
     * number gets the +56 default when the contact stored it without a plus.
     */
    private suspend fun openWhatsAppLink(rawNumber: String, text: String): Boolean {
        val digits = whatsappPhone(rawNumber) ?: return false
        val encoded = URLEncoder.encode(text, Charsets.UTF_8.name())
        val uri = Uri.parse("https://api.whatsapp.com/send?phone=$digits&text=$encoded")
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setPackage(WHATSAPP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!runCatching { service.startActivity(intent) }.isSuccess) return false
        val send = awaitNode(LINK_CHAT_TIMEOUT_MS) { isWhatsAppSend(it) } ?: return false
        return clickNode(send)
    }

    private fun whatsappPhone(raw: String): String? {
        val trimmed = raw.trim()
        val digits = trimmed.filter { it.isDigit() }
        if (digits.isEmpty()) return null
        return if (trimmed.startsWith("+")) digits else "56$digits"
    }

    /**
     * One routine: open the app, use its search affordance, open the matching
     * result, write the text and tap send. Returns null on success or the
     * operator-facing reason that stopped it. No name or text is logged.
     */
    private suspend fun sendViaSearch(app: MessageApp, name: String, text: String): String? {
        val launch = service.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return "app no instalada"
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!runCatching { service.startActivity(launch) }.isSuccess) return "no se pudo abrir"
        delay(APP_LAUNCH_SETTLE_MS)
        val searchEntry = awaitNode(STEP_TIMEOUT_MS) { isSearchEntry(it) } ?: return "sin buscador"
        if (!clickNode(searchEntry)) return "sin buscador"
        delay(STEP_SETTLE_MS)
        val searchField = awaitNode(STEP_TIMEOUT_MS) { isComposeField(it) }
            ?: return "sin campo de búsqueda"
        if (!setNodeText(searchField, name)) return "sin campo de búsqueda"
        delay(SEARCH_RESULT_WAIT_MS)
        if (!clickMatchingResult(name)) return "sin resultado"
        delay(CHAT_OPEN_SETTLE_MS)
        val compose = awaitNode(STEP_TIMEOUT_MS) { isComposeField(it) }
            ?: return "sin campo de mensaje"
        if (!setNodeText(compose, text)) return "sin campo de mensaje"
        delay(STEP_SETTLE_MS)
        val send = awaitNode(STEP_TIMEOUT_MS) { isSendNode(it) } ?: return "sin botón enviar"
        if (!clickNode(send)) return "sin botón enviar"
        return null
    }

    /** Read-only contact lookup for the agent's disambiguation. */
    private fun contacts(command: PhoneCommand.Contacts): CommandOutcome {
        val candidates = chatTitles.candidates() + androidContacts.candidates()
        val ranked = ContactMatcher.rank(command.query, candidates).take(command.limit)
        return CommandOutcome.success(buildJsonObject { put("text", ContactLines.render(ranked)) })
    }

    private suspend fun awaitNode(
        timeoutMs: Long,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            findLiveNode(predicate)?.let { return it }
            delay(NODE_POLL_MS)
        }
        return null
    }

    private fun findLiveNode(
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        liveRoots().forEach { root ->
            findLiveNode(root, predicate)?.let { return it }
        }
        return null
    }

    private fun findLiveNode(
        node: AccessibilityNodeInfo,
        predicate: (AccessibilityNodeInfo) -> Boolean,
    ): AccessibilityNodeInfo? {
        if (node.isVisibleToUser && predicate(node)) return node
        for (index in 0 until node.childCount) {
            findLiveNode(node.getChild(index) ?: continue, predicate)?.let { return it }
        }
        return null
    }

    private suspend fun clickNode(node: AccessibilityNodeInfo): Boolean {
        if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val rect = Rect()
        node.getBoundsInScreen(rect)
        if (rect.width() <= 0 || rect.height() <= 0) return false
        return dispatchTap(rect.centerX().toFloat(), rect.centerY().toFloat(), longPress = false).ok
    }

    private fun setNodeText(node: AccessibilityNodeInfo, text: String): Boolean {
        if (node.isPassword) return false
        val arguments = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
    }

    private suspend fun clickMatchingResult(name: String): Boolean {
        val label = awaitNode(SEARCH_RESULT_WAIT_MS) { isResultLabel(it, name) } ?: return false
        var target: AccessibilityNodeInfo? = label
        while (target != null && !target.isClickable) {
            target = runCatching { target?.parent }.getOrNull()
        }
        return clickNode(target ?: label)
    }

    private fun isSearchEntry(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser || !node.isClickable) return false
        val id = node.viewIdResourceName.orEmpty().lowercase()
        if (id.contains("search")) return true
        return normalizedLabel(node) in SEARCH_LABELS
    }

    private fun isResultLabel(node: AccessibilityNodeInfo, name: String): Boolean {
        if (!node.isVisibleToUser || node.isEditable) return false
        val label = normalizedLabel(node)
        val target = ContactMatcher.normalize(name)
        return target.isNotEmpty() && (label == target || label.contains(target))
    }

    private fun isComposeField(node: AccessibilityNodeInfo): Boolean =
        node.isVisibleToUser && node.isEditable && !node.isPassword

    private fun isSendNode(node: AccessibilityNodeInfo): Boolean {
        if (!node.isVisibleToUser) return false
        val id = node.viewIdResourceName.orEmpty().lowercase()
        if (id.endsWith("/send") || id.contains("send")) return true
        return normalizedLabel(node) in SEND_LABELS
    }

    private fun isWhatsAppSend(node: AccessibilityNodeInfo): Boolean =
        node.isVisibleToUser && node.viewIdResourceName == WHATSAPP_SEND_ID

    private fun normalizedLabel(node: AccessibilityNodeInfo): String =
        ContactMatcher.normalize(
            node.text?.toString().orEmpty() + " " + node.contentDescription?.toString().orEmpty()
        )

    /**
     * Opens the original message through the cached content intent, with the
     * source app's launcher as the fallback. Free (navigation): no gate.
     */
    private suspend fun openAlert(command: PhoneCommand.OpenAlert): CommandOutcome {
        val item = findAlert(command.alertId)
        val raw = command.conversationKey
        val conversationKey = item?.let { inboxConversationKey(it.app, it.conversation) }
            ?: InboxConversationKeys.resolve(raw, ContentIntentRegistry.keys())
            ?: InboxSession.find(raw.orEmpty())?.conversationKey
            ?: raw
        val cachedPackage = conversationKey
            ?.takeIf { it.isNotBlank() }
            ?.let(ContentIntentRegistry::get)
            ?.packageName
        val packageName = item?.packageName?.takeIf { it.isNotBlank() }
            ?: cachedPackage?.takeIf { it.isNotBlank() }
            ?: findPackageByConversationKey(conversationKey)
        val opened = AlertOpener.open(
            service,
            conversationKey,
            packageName,
            notificationKey = item?.notificationKey,
        )
        return if (opened) {
            CommandOutcome.success(buildJsonObject { put("text", "Aviso abierto.") })
        } else {
            CommandOutcome.failure(ALERT_OPEN_FAILED)
        }
    }

    /** The alert item for an id, if the command carries one. A transient failure is not fatal. */
    private suspend fun findAlert(alertId: String?): InboxItem? {
        val id = alertId?.trim().orEmpty()
        if (id.isEmpty()) return null
        return try {
            IduPiClientProvider.client.getInboxItems(ALERT_LOOKUP_LIMIT)
                .firstOrNull { it.id == id }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "alert lookup failed: ${error.javaClass.simpleName}")
            null
        }
    }

    /**
     * Package for the launcher fallback when the content target is cold. Only a
     * composite key carries enough information; a bare conversation name is
     * ambiguous and returns null.
     */
    private suspend fun findPackageByConversationKey(conversationKey: String?): String? {
        val (app, conversation) = InboxConversationKeys.split(conversationKey) ?: return null
        return try {
            IduPiClientProvider.client.getInboxItems(ALERT_LOOKUP_LIMIT)
                .firstOrNull { it.app == app && it.conversation == conversation }
                ?.packageName
                ?.takeIf { it.isNotBlank() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "alert package lookup failed: ${error.javaClass.simpleName}")
            null
        }
    }

    // --- shell (phone-shell, T4) --------------------------------------------

    /**
     * Runs one typed shell operation through the helper (phone-shell T4).
     *
     * The phone classifies the risk and applies its own gate before the helper
     * sees the request; the helper re-validates the allowlist at the execution
     * boundary. The helper's text is the command result the PC displays.
     */
    private suspend fun shell(command: PhoneCommand.Shell): CommandOutcome {
        val risk = ShellCommandRules.riskOf(command.operation)
        if (risk != ShellRisk.FREE) {
            when (val gate = ApprovalGate.checkShell(command.approval, risk, ledger, nowMillis())) {
                is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
                ApprovalGateResult.Allowed -> Unit
            }
        }
        // phone-guardian T2: the app in front is never stopped or restricted by
        // an interactive shell command. The helper re-checks what it can; this
        // covers the foreground package only the accessibility window knows.
        protectForeground(command.operation)?.let { return CommandOutcome.failure(it) }

        return when (val operation = command.operation) {
            is ShellOperation.Scan -> scan()
            is ShellOperation.Batch -> batch(operation)
            else -> executeShellOperation(operation)
        }
    }

    /** The current foreground package, when it is one of the targets. */
    private fun protectForeground(operation: ShellOperation): String? {
        val current = ActiveWindowPackage.current() ?: return null
        val targets = when (operation) {
            is ShellOperation.ForceStop -> listOf(operation.packageName)
            is ShellOperation.Standby -> listOf(operation.packageName)
            is ShellOperation.FreeRam -> operation.packages
            is ShellOperation.Batch,
            -> return operation.steps.firstNotNullOfOrNull(::protectForeground)
            else -> return null
        }
        return if (current in targets) "paquete protegido" else null
    }

    /**
     * `shell scan` runs entirely in the app (phone-shell T4b): sizes, usage and
     * candidates; the text carries the JSON block the agent reads.
     */
    private suspend fun scan(): CommandOutcome = scanCollector.scan().fold(
        onSuccess = { text ->
            CommandOutcome.success(buildJsonObject { put("text", text) })
        },
        onFailure = { error ->
            CommandOutcome.failure(error.message ?: "no se pudo analizar el teléfono")
        },
    )

    /**
     * Runs a plan in order through the helper, continuing past a failed step.
     * Each step is a normal `shell` call, so the helper re-validates it at the
     * execution boundary. The command result carries one Spanish summary plus
     * the per-step JSON.
     */
    private suspend fun batch(operation: ShellOperation.Batch): CommandOutcome {
        val outcomes = operation.steps.map { step ->
            val result = bridgeExecute(step)
            val bridge = result.getOrNull()
            BatchStepOutcome(
                step = step,
                ok = bridge?.ok == true,
                text = bridge?.text
                    ?: result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() }
                    ?: SHELL_UNAVAILABLE,
            )
        }
        return CommandOutcome.success(buildJsonObject {
            put("text", PhoneBatchSummary.render(outcomes))
            put("steps", PhoneBatchSummary.json(outcomes))
        })
    }

    /**
     * Runs one helper call and, when the bridge is unavailable, ONE recovery
     * and ONE retry (phone-shell T7).
     *
     * The retry is deliberately bounded: a command never starts a second
     * recovery, even when the retried call also finds the bridge down. An
     * off-Wi-Fi skip surfaces the owner-facing "vuelve a tu Wi-Fi de casa"
     * message instead of a bare "puente no disponible".
     */
    private suspend fun bridgeExecute(operation: ShellOperation): Result<BridgeResult> {
        val first = shellBridge.execute(operation)
        if (!ShellBridgeAvailability.isUnavailable(first)) return first
        val recovery = ShellBridgeRecovery.recover(service, trigger = "command")
        return when (
            val decision = ShellBridgeRecoveryPolicy.retryDecision(recovery, alreadyRetried = false)
        ) {
            ShellBridgeRecoveryPolicy.RetryDecision.RetryOnce -> {
                val retried = shellBridge.execute(operation)
                if (ShellBridgeAvailability.isUnavailable(retried)) {
                    Result.failure(
                        BridgeUnavailableException(ShellBridgeRecoveryPolicy.RETRY_FAILED_MESSAGE)
                    )
                } else {
                    retried
                }
            }
            is ShellBridgeRecoveryPolicy.RetryDecision.Fail ->
                Result.failure(BridgeUnavailableException(decision.message))
        }
    }

    private suspend fun executeShellOperation(operation: ShellOperation): CommandOutcome {
        val result = bridgeExecute(operation)
        return result.fold(
            onSuccess = { bridge ->
                if (!bridge.ok) {
                    CommandOutcome.failure(bridge.text.ifBlank { SHELL_FAILED })
                } else {
                    CommandOutcome.success(buildJsonObject {
                        put("text", bridge.text)
                        bridge.path?.let { put("path", it) }
                        bridge.freeBefore?.let { put("freeBefore", it) }
                        bridge.freeAfter?.let { put("freeAfter", it) }
                    })
                }
            },
            onFailure = { error ->
                CommandOutcome.failure(
                    error.message?.takeIf { it.isNotBlank() } ?: SHELL_UNAVAILABLE
                )
            },
        )
    }

    private suspend fun systemControl(command: PhoneCommand.SystemControl): CommandOutcome {
        if (!command.action.isReadOnlyOrNavigation) {
            refusal(
                ApprovalGate.checkDevice(
                    approval = command.approval,
                    ledger = ledger,
                    nowMillis = nowMillis(),
                )
            )?.let { return it }
        }
        return systemController.execute(command)
    }

    // --- phone guardian (phone-guardian T2) --------------------------------

    /**
     * Owns the watch list and the pass. `list` is free and `remove` only
     * restores the app, so neither needs a gate; `add` and `run` change the
     * phone and check the same optimization approval as a shell step. `add`
     * turns the switch on: the owner (or the PC acting for them) explicitly
     * asked to keep that app in check.
     */
    private suspend fun guardian(command: PhoneCommand.Guardian): CommandOutcome {
        if (command.action == "list") {
            return CommandOutcome.success(buildJsonObject {
                put("text", guardianListText(GuardianStore(service).load()))
            })
        }
        // `remove` restores the app's normal behaviour: it never needs a gate.
        if (command.action != "remove") {
            when (val gate = ApprovalGate.checkShell(
                command.approval,
                ShellRisk.OPTIMIZATION,
                ledger,
                nowMillis(),
            )) {
                is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
                ApprovalGateResult.Allowed -> Unit
            }
        }

        val store = GuardianStore(service)
        return when (command.action) {
            "add" -> {
                val pkg = command.packageName ?: return CommandOutcome.failure("falta el paquete")
                if (ShellCommandRules.isProtected(pkg)) {
                    return CommandOutcome.failure("paquete protegido")
                }
                val level = GuardianLevel.fromWire(command.level)
                    ?: return CommandOutcome.failure("nivel inválido")
                store.setEnabled(true)
                val state = store.add(
                    packageName = pkg,
                    level = level,
                    source = GuardianSource.OWNER,
                )
                val entry = state.entries.first { it.packageName == pkg }
                GuardianRunner(service).applyEntry(entry)
                GuardianScheduler.attach(service)
                CommandOutcome.success(buildJsonObject {
                    put("text", "Guardián: $pkg en nivel ${level.wire}.")
                })
            }
            "remove" -> {
                val pkg = command.packageName ?: return CommandOutcome.failure("falta el paquete")
                val entry = store.load().entries.firstOrNull { it.packageName == pkg }
                store.remove(pkg)
                if (entry != null) {
                    GuardianRunner(service).restoreEntry(entry)
                } else {
                    GuardianRunner(service).restorePackage(pkg)
                }
                CommandOutcome.success(buildJsonObject {
                    put("text", "Guardián: $pkg fuera de la lista.")
                })
            }
            "run" -> {
                if (!store.load().enabled) {
                    return CommandOutcome.failure("el guardián está apagado")
                }
                val report: GuardianReport = GuardianRunner(service).runPass(screenOff = false)
                CommandOutcome.success(buildJsonObject {
                    put("text", report.commandText())
                    put("apps", report.apps)
                    put("failures", report.failures)
                    report.ramBeforeMb?.let { put("ramBeforeMb", it) }
                    report.ramAfterMb?.let { put("ramAfterMb", it) }
                })
            }
            else -> CommandOutcome.failure("acción inválida")
        }
    }

    // --- Phone images for presentations (presentations F1) -----------------

    /**
     * `media list` reads the phone's images and `media pull` uploads the chosen
     * ids to the PC. Both are reads on the phone, so no approval card; the
     * result carries only ids, counts and local PC paths.
     */
    private suspend fun media(command: PhoneCommand.Media): CommandOutcome {
        if (!MediaPermissions.hasRead(service)) {
            return CommandOutcome.failure(MediaPermissions.MISSING_MESSAGE)
        }
        return when (command.action) {
            "list" -> {
                val filter = PhoneMediaFilter(
                    app = command.app,
                    sinceMinutes = command.sinceMinutes,
                    limit = command.limit,
                )
                when (val result = phoneMedia.list(filter)) {
                    is AndroidPhoneMedia.ListResult.MissingPermission ->
                        CommandOutcome.failure(MediaPermissions.MISSING_MESSAGE)
                    is AndroidPhoneMedia.ListResult.Images -> CommandOutcome.success(
                        buildJsonObject {
                            put("count", result.images.size)
                            put("app", command.app)
                            put(
                                "images",
                                buildJsonArray {
                                    for (image in result.images) {
                                        add(
                                            buildJsonObject {
                                                put("id", image.id)
                                                put("name", image.name)
                                                put("size", image.size)
                                                put("takenAt", image.takenAt)
                                            }
                                        )
                                    }
                                },
                            )
                        }
                    )
                }
            }
            "pull" -> {
                val uploadedEntries = mutableListOf<kotlinx.serialization.json.JsonElement>()
                val failedEntries = mutableListOf<kotlinx.serialization.json.JsonElement>()
                for (id in command.ids) {
                    val file = try {
                        phoneMedia.read(id)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: IllegalStateException) {
                        failedEntries += buildJsonObject {
                            put("id", id)
                            put("error", "demasiado grande")
                        }
                        continue
                    } catch (_: Exception) {
                        failedEntries += buildJsonObject {
                            put("id", id)
                            put("error", "no se pudo leer")
                        }
                        continue
                    }
                    if (file == null) {
                        failedEntries += buildJsonObject {
                            put("id", id)
                            put("error", "no encontrada")
                        }
                        continue
                    }
                    val path = try {
                        IduPiClientProvider.client.uploadPhoneMedia(
                            command.id,
                            file.name,
                            file.bytes,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    if (path == null) {
                        failedEntries += buildJsonObject {
                            put("id", id)
                            put("error", "no se pudo subir")
                        }
                    } else {
                        uploadedEntries += buildJsonObject {
                            put("id", id)
                            put("path", path)
                            put("size", file.bytes.size)
                        }
                    }
                }
                CommandOutcome.success(
                    buildJsonObject {
                        put("uploaded", buildJsonArray { uploadedEntries.forEach { add(it) } })
                        put("failed", buildJsonArray { failedEntries.forEach { add(it) } })
                    }
                )
            }
            else -> CommandOutcome.failure("acción inválida")
        }
    }

    // --- LAN devices (lan-devices T1) -------------------------------------

    /**
     * `devices list|scan` are reads; `pair|pin|do` pass the `device` approval
     * gate and reach a driver only after the name/id resolves to one device.
     */
    private suspend fun devices(command: PhoneCommand.Devices): CommandOutcome {
        val repository = LanRepository.get(service)
        return when (command.action) {
            "list" -> {
                val devices = repository.devices()
                lanList(repository, devices, xiaomiControls(devices))
            }
            "scan" -> {
                val devices = repository.scan()
                Log.i(LAN_TAG, "scan devices=${devices.size}")
                lanList(repository, devices, xiaomiControls(devices))
            }
            "get" -> {
                // Xiaomi sensors (T2): one device and an optional sensor key.
                val query = command.deviceId ?: return CommandOutcome.failure("falta el id")
                val match = repository.resolve(query)
                val device = match.device ?: return CommandOutcome.failure(
                    if (match.ambiguous) {
                        "Hay más de un dispositivo: " +
                            match.candidates.joinToString(" | ") { it.displayName }
                    } else {
                        "No conozco «$query». Ejecuta devices scan primero."
                    }
                )
                if (device.kind != LanKind.XIAOMI) {
                    return CommandOutcome.failure("«${device.name}» no reporta sensores.")
                }
                val result = withContext(Dispatchers.IO) {
                    xiaomi.sensors(device.id, command.sensor)
                }
                Log.i(LAN_TAG, "get device=${device.id} ok=${result.ok}")
                if (result.ok) {
                    CommandOutcome.success(buildJsonObject { put("text", result.text) })
                } else {
                    CommandOutcome.failure(result.text)
                }
            }
            "set" -> {
                // Home-control T2: labelling changes nothing on the device, so
                // the server classifies it as a free command.
                val query = command.deviceId ?: return CommandOutcome.failure("falta el id")
                val match = repository.resolve(query)
                val device = match.device ?: return CommandOutcome.failure(
                    if (match.ambiguous) {
                        "Hay más de un dispositivo: " +
                            match.candidates.joinToString(" | ") { it.displayName }
                    } else {
                        "No conozco «$query». Ejecuta devices scan primero."
                    }
                )
                val before = repository.homeState().devices[device.id]
                val oldDisplay = before?.nickname ?: device.name
                if (!repository.setHomeLabel(device.id, command.room, command.nickname)) {
                    return CommandOutcome.failure("No pude guardar los datos de «${device.name}».")
                }
                val entry = repository.homeState().devices[device.id]
                val room = entry?.room
                val text = when {
                    room != null && command.nickname != null ->
                        "«$oldDisplay» ahora está en $room y se llama «${command.nickname}»."
                    room != null -> "«$oldDisplay» ahora está en $room."
                    else -> "«$oldDisplay» ahora se llama «${command.nickname}»."
                }
                CommandOutcome.success(buildJsonObject { put("text", text) })
            }
            "care", "explain", "apply", "revert",
            "adb-pair", "adb-connect", "adb-shell",
            -> {
                val mutating = command.action in setOf(
                    "apply", "revert", "adb-pair", "adb-connect", "adb-shell",
                ) || (command.action == "care" && command.op == "optimize")
                if (mutating) {
                    when (val gate = ApprovalGate.checkDevice(
                        command.approval,
                        ledger,
                        nowMillis(),
                    )) {
                        is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
                        ApprovalGateResult.Allowed -> Unit
                    }
                }
                val query = command.deviceId ?: return CommandOutcome.failure("falta el id")
                val match = repository.resolve(query)
                val device = match.device ?: return CommandOutcome.failure(
                    if (match.ambiguous) {
                        "Hay más de un dispositivo: " +
                            match.candidates.joinToString(" | ") { it.displayName }
                    } else {
                        "No conozco «$query». Ejecuta devices scan primero."
                    }
                )
                val care = repository.care()
                when (command.action) {
                    "care" -> when (command.op) {
                        "options" -> {
                            val options = care.options(device)
                            CommandOutcome.success(buildJsonObject {
                                put(
                                    "text",
                                    if (options.isEmpty()) {
                                        "Sin opciones de cuidado para este equipo."
                                    } else {
                                        CareCatalog.lines(options)
                                    },
                                )
                                put("options", options.size)
                            })
                        }
                        "info" -> careOutcome(care.info(device))
                        "updates" -> careOutcome(care.updates(device))
                        "optimize" -> careOutcome(care.optimize(device))
                        else -> CommandOutcome.failure("operación inválida")
                    }
                    "explain" -> {
                        val key = command.careKey ?: return CommandOutcome.failure("falta la clave")
                        val option = care.find(device, key)
                            ?: return CommandOutcome.failure(
                                "No conozco esa opción para este equipo."
                            )
                        CommandOutcome.success(buildJsonObject {
                            put("text", CareCatalog.explain(option))
                        })
                    }
                    "apply" -> {
                        val key = command.careKey ?: return CommandOutcome.failure("falta la clave")
                        careOutcome(care.apply(device, key))
                    }
                    "revert" -> {
                        val key = command.careKey ?: return CommandOutcome.failure("falta la clave")
                        careOutcome(care.revert(device, key))
                    }
                    "adb-pair" -> {
                        val port = command.port ?: return CommandOutcome.failure("falta el puerto")
                        val code = command.code ?: return CommandOutcome.failure("falta el código")
                        val host = command.host ?: device.ip
                        careOutcome(care.adbPair(device, host, port, code))
                    }
                    "adb-connect" -> careOutcome(care.adbConnect(device, command.port))
                    "adb-shell" -> {
                        val commandText = command.cmd
                            ?: return CommandOutcome.failure("falta el comando")
                        careOutcome(care.adbShell(device, commandText))
                    }
                    else -> CommandOutcome.failure("acción inválida")
                }
            }
            "pair", "pin", "do" -> {
                when (val gate = ApprovalGate.checkDevice(
                    command.approval,
                    ledger,
                    nowMillis(),
                )) {
                    is ApprovalGateResult.Refused -> return CommandOutcome.failure(gate.error)
                    ApprovalGateResult.Allowed -> Unit
                }
                val query = command.deviceId ?: return CommandOutcome.failure("falta el id")
                val match = repository.resolve(query)
                val device = match.device ?: return CommandOutcome.failure(
                    if (match.ambiguous) {
                        "Hay más de un dispositivo: " +
                            match.candidates.joinToString(" | ") { it.displayName }
                    } else {
                        "No conozco «$query». Ejecuta devices scan primero."
                    }
                )
                if (device.kind == LanKind.XIAOMI) {
                    val action = command.doAction ?: return CommandOutcome.failure("falta la acción")
                    val result = withContext(Dispatchers.IO) {
                        xiaomi.doAction(device.id, action, command.doValue)
                    }
                    Log.i(LAN_TAG, "do device=${device.id} action=$action ok=${result.ok}")
                    return if (result.ok) {
                        CommandOutcome.success(buildJsonObject { put("text", result.text) })
                    } else {
                        CommandOutcome.failure(result.text)
                    }
                }
                if (repository.driverFor(device) == null) {
                    return CommandOutcome.failure("No tengo control para «${device.name}».")
                }
                when (command.action) {
                    "pair" -> lanResult(repository.pair(device))
                    "pin" -> {
                        val pin = command.pin ?: return CommandOutcome.failure("falta el PIN")
                        lanResult(repository.pair(device, pin))
                    }
                    else -> {
                        val action = LanAction.parse(command.doAction.orEmpty(), command.doValue)
                            ?: return CommandOutcome.failure("No entiendo esa acción.")
                        Log.i(LAN_TAG, "do device=${device.id} action=${action.wireName()}")
                        lanResult(repository.execute(device, action))
                    }
                }
            }
            else -> CommandOutcome.failure("acción inválida")
        }
    }

    private fun lanList(
        repository: LanRepository,
        devices: List<LanDevice>,
        controlsById: Map<String, String> = emptyMap(),
    ): CommandOutcome = CommandOutcome.success(buildJsonObject {
        put("text", repository.wireLines(devices, controlsById))
        put("devices", devices.size)
    })

    /**
     * Control vocabulary for the Xiaomi rows. A spec failure never breaks the
     * LAN list: the rows stay, `controls` falls back to `-`.
     */
    private suspend fun xiaomiControls(devices: List<LanDevice>): Map<String, String> {
        if (devices.none { it.kind == LanKind.XIAOMI }) return emptyMap()
        return withContext(Dispatchers.IO) {
            runCatching { xiaomi.rows().associate { it.lanId to it.controls } }
                .getOrDefault(emptyMap())
        }
    }

    private fun careOutcome(result: CareResult): CommandOutcome =
        if (result.ok) {
            CommandOutcome.success(buildJsonObject { put("text", result.text) })
        } else {
            CommandOutcome.failure(result.text)
        }

    private fun lanResult(result: LanDriverResult): CommandOutcome =
        if (result.ok) {
            CommandOutcome.success(buildJsonObject { put("text", result.text) })
        } else {
            CommandOutcome.failure(result.text)
        }

    // --- settings (phone-dashboard, T7) -------------------------------------

    /**
     * Opens one of the fixed Settings screens. The allowlist lives in the
     * command type, so the PC can never send a free-form intent; every intent
     * starts from the accessibility service with FLAG_ACTIVITY_NEW_TASK, the
     * same way [open] starts an app.
     */
    private fun settings(screen: SettingsScreen, packageName: String?): CommandOutcome {
        when (screen) {
            SettingsScreen.APP -> {
                val pkg = packageName.orEmpty()
                if (!isValidPackageName(pkg)) {
                    return CommandOutcome.failure(PACKAGE_INVALID)
                }
                if (!isInstalled(pkg)) {
                    return CommandOutcome.failure("app no instalada: $pkg")
                }
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", pkg, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return openOrFail(intent, "Ajustes de la app abiertos")
            }
            SettingsScreen.DEVICE_CARE -> {
                // Verified on the owner's Samsung: com.samsung.android.lool
                // resolves this to its Device Care dashboard.
                val deviceCare = Intent(SAMSUNG_DEVICE_CARE_ACTION).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (startSettings(deviceCare)) {
                    return settingsSuccess("Cuidado del dispositivo abierto")
                }
                // No Device Care on this phone: storage is the closest screen
                // the optimization playbook already uses, and the answer says
                // it fell back.
                if (startSettings(storageIntent())) {
                    return settingsSuccess(
                        "Ajustes de almacenamiento abiertos (sin Cuidado del dispositivo)",
                        fallback = true,
                    )
                }
                return CommandOutcome.failure(SETTINGS_UNAVAILABLE)
            }
            SettingsScreen.STORAGE ->
                return openOrFail(storageIntent(), "Ajustes de almacenamiento abiertos")
            SettingsScreen.BATTERY -> {
                val intent = Intent(Intent.ACTION_POWER_USAGE_SUMMARY).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return openOrFail(intent, "Uso de batería abierto")
            }
            SettingsScreen.APPS -> {
                val intent = Intent(Settings.ACTION_APPLICATION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                return openOrFail(intent, "Ajustes de aplicaciones abiertos")
            }
        }
    }

    private fun storageIntent(): Intent =
        Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    /** True when the phone has an activity for [intent] and it started. */
    private fun startSettings(intent: Intent): Boolean = try {
        service.startActivity(intent)
        true
    } catch (error: ActivityNotFoundException) {
        false
    } catch (error: Exception) {
        Log.w(TAG, "could not open a settings screen: ${error.javaClass.simpleName}")
        false
    }

    private fun openOrFail(intent: Intent, message: String): CommandOutcome =
        if (startSettings(intent)) {
            settingsSuccess(message)
        } else {
            CommandOutcome.failure(SETTINGS_UNAVAILABLE)
        }

    private fun settingsSuccess(message: String, fallback: Boolean = false): CommandOutcome =
        CommandOutcome.success(buildJsonObject {
            put("message", message)
            if (fallback) put("fallback", true)
        })

    /**
     * The package must be installed. A package the phone cannot see is refused
     * with its id, never silently opened at the Settings root.
     */
    @Suppress("DEPRECATION")
    private fun isInstalled(packageName: String): Boolean = try {
        service.packageManager.getPackageInfo(packageName, 0)
        true
    } catch (error: PackageManager.NameNotFoundException) {
        false
    }

    /** The target exactly as the server normalized it (`text`, id, or `x,y`). */
    private fun commandTarget(target: NodeTarget): String = when (target) {
        is NodeTarget.Text -> target.text
        is NodeTarget.Id -> target.id
        is NodeTarget.Point -> "${target.x},${target.y}"
    }

    /**
     * Turns a refused gate into the result the server expects. Only a refused
     * risky node carries `result.nodeText`, which the server uses to build the
     * approval request.
     */
    private fun refusal(result: ApprovalGateResult): CommandOutcome? = when (result) {
        ApprovalGateResult.Allowed -> null
        is ApprovalGateResult.Refused -> CommandOutcome(
            ok = false,
            result = result.nodeText?.takeIf { it.isNotBlank() }?.let { nodeText ->
                buildJsonObject { put("nodeText", nodeText) }
            },
            error = result.error,
        )
    }

    companion object {
        private const val TAG = "PhoneCommandExecutor"
        private const val LAN_TAG = "IdupiLan"

        const val PASSWORD_FIELD = "campo de contraseña"
        private const val INTERNAL_ERROR = "error interno"
        private const val PACKAGE_INVALID = "paquete inválido"
        private const val SETTINGS_UNAVAILABLE = "no se pudo abrir el ajuste"
        private const val SHELL_UNAVAILABLE = "puente no disponible"
        private const val SHELL_FAILED = "no se pudo ejecutar"
        private const val NO_QUICK_REPLY = "sin respuesta rápida"
        private const val ALERT_OPEN_FAILED = "No se pudo abrir el aviso."
        /** The server's inbox list accepts up to 200; a cold cache may need an older alert. */
        private const val ALERT_LOOKUP_LIMIT = 200

        /** Samsung Device Care dashboard (phone-dashboard T7, verified on the owner's phone). */
        private const val SAMSUNG_DEVICE_CARE_ACTION = "com.samsung.android.sm.ACTION_DASHBOARD"

        /** agent direct actions T3: path/app only, never the recipient or text. */
        private const val MESSAGE_TAG = "IdupiMessage"
        private const val WHATSAPP_PACKAGE = "com.whatsapp"
        private const val WHATSAPP_SEND_ID = "com.whatsapp:id/send"
        private const val LINK_CHAT_TIMEOUT_MS = 8_000L
        private const val STEP_TIMEOUT_MS = 3_000L
        private const val SEARCH_RESULT_WAIT_MS = 3_000L
        private const val NODE_POLL_MS = 250L
        private const val APP_LAUNCH_SETTLE_MS = 800L
        private const val STEP_SETTLE_MS = 400L
        private const val CHAT_OPEN_SETTLE_MS = 800L

        private val SEARCH_LABELS = setOf("buscar", "search")
        private val SEND_LABELS = setOf("enviar", "send", "send message")

        private const val TAP_MILLIS = 50L
        private const val LONG_PRESS_MILLIS = 600L
        private const val SCROLL_MILLIS = 300L
        private const val GESTURE_TIMEOUT_MILLIS = 3_000L
    }
}
