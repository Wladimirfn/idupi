package com.idupi.app.data.inbox

/**
 * Hand-off for "the owner opened a chat outside IDUPI" (notification-flow T9).
 *
 * The accessibility service sees the chat header while the owner types or
 * reads; it records the app + conversation here. The notification listener
 * drains these markers on its reminder tick, closes any matching open stack
 * and offers its suggested reply to the bubble. A short cooldown keeps a
 * stream of content events from enqueuing the same chat repeatedly.
 */
object InboxSelfOpenHost {

    data class OpenedChat(
        val app: String,
        val conversation: String,
        val packageName: String,
        val openedAtMillis: Long,
    )

    private const val COOLDOWN_MILLIS = 30_000L
    private const val MAX_OPENED = 20

    private val lock = Any()
    private val opened = LinkedHashMap<String, OpenedChat>()
    private var listener: ((OpenedChat) -> Unit)? = null

    /** The notification listener handles headers as soon as they appear. */
    fun attach(listener: (OpenedChat) -> Unit) {
        synchronized(lock) { this.listener = listener }
    }

    fun detach() {
        synchronized(lock) { listener = null }
    }

    fun markOpened(
        app: String,
        conversation: String,
        packageName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        if (app.isBlank() || conversation.isBlank()) return
        val key = inboxConversationKey(app, conversation)
        var chat: OpenedChat? = null
        var callback: ((OpenedChat) -> Unit)? = null
        synchronized(lock) {
            val existing = opened[key]
            if (existing != null && nowMillis - existing.openedAtMillis < COOLDOWN_MILLIS) {
                return
            }
            opened.remove(key)
            chat = OpenedChat(app, conversation, packageName, nowMillis)
            opened[key] = chat!!
            while (opened.size > MAX_OPENED) {
                val oldest = opened.keys.firstOrNull() ?: break
                opened.remove(oldest)
            }
            callback = listener
        }
        val ready = chat ?: return
        callback?.invoke(ready)
    }

    /** Drains the markers; the listener handles each one on its tick. */
    fun take(): List<OpenedChat> = synchronized(lock) {
        val list = opened.values.toList()
        opened.clear()
        list
    }

    fun clear() {
        synchronized(lock) { opened.clear() }
    }
}
