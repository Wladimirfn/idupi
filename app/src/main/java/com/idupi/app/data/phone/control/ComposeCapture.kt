package com.idupi.app.data.phone.control

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import com.idupi.app.data.inbox.ChatHeaderPolicy
import com.idupi.app.data.inbox.ComposeSendPolicy
import com.idupi.app.data.inbox.ComposeTypingState
import com.idupi.app.data.inbox.ForegroundAppTracker
import com.idupi.app.data.inbox.HeaderCandidate
import com.idupi.app.data.inbox.InboxSelfOpenHost
import com.idupi.app.data.inbox.InboxStyleSamples
import com.idupi.app.data.inbox.SendButtonMatcher
import com.idupi.app.domain.model.InboxApp

/**
 * notification-flow T10b/T9: watches the compose field of followed messaging
 * apps. When the owner taps send and the field clears, the last text becomes a
 * style sample under the chat header's conversation; the same header tells T9
 * that the owner opened a pending chat.
 *
 * Only editable, non-password nodes produce samples. The text is never logged.
 */
class ComposeCapture(
    private val service: AccessibilityService,
    private val followedApps: () -> Set<String>,
) {

    private var currentPackage: String? = null
    private var currentConversation: String? = null
    private var typing = ComposeTypingState()
    private var lastHeaderScanAtMillis = 0L

    fun onEvent(event: AccessibilityEvent) {
        val packageName = event.packageName?.toString()?.takeIf { it.isNotBlank() } ?: return
        if (packageName == service.packageName) return
        val app = InboxApp.fromPackageName(packageName) ?: return
        if (app.isMail) return
        val followed = followedApps()
        if (app.id !in followed && packageName !in followed) return
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED,
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED,
            -> onWindow(event, packageName, app.id)

            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> onTextChanged(event, packageName, app.id)
            AccessibilityEvent.TYPE_VIEW_CLICKED -> onClicked(event, packageName, app.id)
            else -> Unit
        }
    }

    /** The service lost accessibility: forget the field and the chat. */
    fun reset() {
        currentPackage = null
        currentConversation = null
        typing = ComposeTypingState()
        lastHeaderScanAtMillis = 0L
    }

    private fun onWindow(event: AccessibilityEvent, packageName: String, appId: String) {
        if (currentPackage != packageName) {
            reset()
            currentPackage = packageName
        }
        val now = SystemClock.uptimeMillis()
        val force = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        if (!force && now - lastHeaderScanAtMillis < HEADER_SCAN_INTERVAL_MILLIS) return
        lastHeaderScanAtMillis = now
        val conversation = readConversation(appId)
        if (conversation == null) {
            currentConversation = null
            ForegroundAppTracker.clearChat(packageName)
            return
        }
        if (conversation != currentConversation) {
            currentConversation = conversation
            typing = ComposeTypingState()
            ForegroundAppTracker.onChat(appId, conversation, packageName)
            InboxSelfOpenHost.markOpened(
                app = appId,
                conversation = conversation,
                packageName = packageName,
            )
        }
    }

    private fun onTextChanged(event: AccessibilityEvent, packageName: String, appId: String) {
        if (currentPackage != packageName) {
            reset()
            currentPackage = packageName
        }
        if (currentConversation == null) onWindow(event, packageName, appId)
        val conversation = currentConversation ?: return
        val source = event.source ?: return
        val text = event.text?.lastOrNull()?.toString() ?: source.text?.toString().orEmpty()
        val update = ComposeSendPolicy.onTextChanged(
            state = typing,
            text = text,
            editable = source.isEditable,
            password = source.isPassword,
            nowMillis = SystemClock.uptimeMillis(),
        )
        typing = update.state
        val sent = update.sentText?.trim().orEmpty()
        if (sent.isEmpty()) return
        InboxStyleSamples.record(
            context = service,
            app = appId,
            conversation = conversation,
            text = sent,
            source = InboxStyleSamples.SOURCE_COMPOSE,
        )
    }

    private fun onClicked(event: AccessibilityEvent, packageName: String, appId: String) {
        if (currentPackage != packageName) {
            reset()
            currentPackage = packageName
        }
        val source = event.source ?: return
        val label = source.text?.toString() ?: event.text?.lastOrNull()?.toString()
        if (!SendButtonMatcher.isSendButton(
                id = source.viewIdResourceName,
                description = source.contentDescription?.toString(),
                text = label,
            )
        ) {
            return
        }
        typing = ComposeSendPolicy.onSendClicked(typing, SystemClock.uptimeMillis())
    }

    private fun readConversation(appId: String): String? {
        val root = runCatching { service.rootInActiveWindow }.getOrNull() ?: return null
        val screenHeight = service.resources.displayMetrics.heightPixels
        val candidates = ArrayList<HeaderCandidate>(32)
        collect(root, candidates, depth = 0)
        return ChatHeaderPolicy.conversationFor(appId, candidates, screenHeight)
    }

    private fun collect(node: android.view.accessibility.AccessibilityNodeInfo, out: MutableList<HeaderCandidate>, depth: Int) {
        if (depth > MAX_TREE_DEPTH || out.size >= MAX_HEADER_CANDIDATES) return
        if (node.isVisibleToUser) {
            val text = node.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                ?: node.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }
            if (text != null) {
                val bounds = Rect()
                node.getBoundsInScreen(bounds)
                out += HeaderCandidate(
                    id = node.viewIdResourceName,
                    text = text,
                    topPx = bounds.top,
                    visible = true,
                )
            }
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            collect(child, out, depth + 1)
        }
    }

    private companion object {
        const val HEADER_SCAN_INTERVAL_MILLIS = 1_000L
        const val MAX_TREE_DEPTH = 20
        const val MAX_HEADER_CANDIDATES = 80
    }
}
