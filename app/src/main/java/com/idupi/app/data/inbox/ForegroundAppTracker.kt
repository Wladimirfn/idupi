package com.idupi.app.data.inbox

/**
 * The app currently in the foreground (notification-flow T9), fed by the
 * accessibility service's window events. The notification listener uses it to
 * tell "the owner opened this chat" from an app's own notification cleanup.
 */
object ForegroundAppTracker {

    data class OpenChat(
        val app: String,
        val conversation: String,
        val packageName: String,
    )

    @Volatile
    private var packageName: String? = null

    @Volatile
    private var chat: OpenChat? = null

    fun onForeground(pkg: String?) {
        val next = pkg?.takeIf { it.isNotBlank() }
        packageName = next
        // Leaving the chat's app invalidates the cached header.
        if (next != chat?.packageName) chat = null
    }

    /** The compose capture's current header; only valid while its app is in front. */
    fun onChat(app: String, conversation: String, packageName: String) {
        if (app.isBlank() || conversation.isBlank() || packageName.isBlank()) return
        this.packageName = packageName
        chat = OpenChat(app, conversation, packageName)
    }

    fun current(): String? = packageName

    fun currentChat(): OpenChat? =
        chat?.takeIf { it.packageName == packageName }

    /** The app is open but the header no longer names a chat (chat list). */
    fun clearChat(packageName: String? = null) {
        if (packageName == null || chat?.packageName == packageName) chat = null
    }

    fun isForeground(pkg: String?): Boolean =
        !pkg.isNullOrBlank() && pkg == packageName
}
