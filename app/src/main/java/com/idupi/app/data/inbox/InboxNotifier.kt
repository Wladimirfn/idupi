package com.idupi.app.data.inbox

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat

/** Retires inbox notifications from older builds without touching other IDUPI channels. */
class InboxNotifier(private val context: Context) {
    private val notifications = NotificationManagerCompat.from(context)

    fun cancelConversation(conversationKey: String) {
        runCatching {
            notifications.cancel(InboxNotificationStack.notificationId(conversationKey))
        }
    }

    companion object {
        const val EXTRA_OPEN_ALERTS = "com.idupi.app.extra.OPEN_ALERTS"
        const val EXTRA_QUIET_APP = "com.idupi.app.extra.QUIET_APP"
        const val EXTRA_QUIET_CONVERSATION = "com.idupi.app.extra.QUIET_CONVERSATION"

        private val dedicatedChannels = setOf(
            "idupi_inbox_quiet_messages",
            "idupi_inbox_reminders",
            "idupi_inbox_capture_summary",
        )

        fun clearLegacyInboxPosts(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            runCatching {
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.activeNotifications.filter { post ->
                    post.notification.channelId in dedicatedChannels ||
                        post.notification.extras.containsKey(EXTRA_QUIET_APP)
                }.forEach { post -> manager.cancel(post.tag, post.id) }
            }
        }
    }
}
