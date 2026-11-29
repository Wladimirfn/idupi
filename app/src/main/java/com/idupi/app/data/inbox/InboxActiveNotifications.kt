package com.idupi.app.data.inbox

import android.app.PendingIntent
import com.idupi.app.domain.model.InboxItem

/**
 * Live access to the notifications still in the shade (alert actions
 * follow-up). The notification listener is the only component the platform
 * lets call `getActiveNotifications`; it attaches here while connected.
 *
 * The open-alert path uses this before falling back to launching the app: a
 * captured notification may have no cached content intent (the process
 * restarted) while the notification itself is still alive, and its own content
 * intent reaches the exact conversation.
 */
object InboxActiveNotifications {

    @Volatile
    private var listener: InboxNotificationListener? = null

    fun attach(service: InboxNotificationListener) {
        listener = service
    }

    fun detach(service: InboxNotificationListener) {
        if (listener === service) listener = null
    }

    fun isAttached(): Boolean = listener != null

    /** The item's original notification, when it is still in the shade. */
    fun contentIntent(item: InboxItem): PendingIntent? =
        contentIntent(
            notificationKey = item.notificationKey,
            conversationKey = inboxConversationKey(item.app, item.conversation),
        )

    /**
     * Exact notification key first (the app uploads it with the item), then the
     * conversation's captured keys, then a parsed scan for a restart where the
     * process-local session is empty.
     */
    fun contentIntent(notificationKey: String?, conversationKey: String?): PendingIntent? {
        val service = listener ?: return null
        val key = notificationKey?.trim().orEmpty()
        if (key.isNotEmpty()) {
            exact(service, key)?.let { return it }
        }
        if (!conversationKey.isNullOrBlank()) {
            InboxSession.forConversation(conversationKey).asReversed().forEach { entry ->
                exact(service, entry.notificationKey)?.let { return it }
            }
            service.activeContentIntentForConversation(conversationKey)?.let { return it }
        }
        return null
    }

    private fun exact(service: InboxNotificationListener, key: String): PendingIntent? =
        runCatching {
            service.activeNotifications
                ?.firstOrNull { it?.key == key }
                ?.notification
                ?.contentIntent
        }.getOrNull()
}
