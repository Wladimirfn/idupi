package com.idupi.app.data.inbox

import android.app.PendingIntent

/** One captured notification's open target, keyed by `app|conversation`. */
data class AlertOpenTarget(
    /** The notification's own content intent; null when the app had none. */
    val contentIntent: PendingIntent?,
    /** Package to launch when the content intent is gone (the launcher fallback). */
    val packageName: String,
)

/**
 * In-memory cache of the notification content intents IDUPI captured (alert
 * actions T2), keyed by the same `app|conversation` as [ReplyActionRegistry].
 *
 * The notification listener registers the target before the shade policy can
 * clear the notification, so "Abrir" in Alertas and the `open-alert` command
 * can reach the original message even after the shade entry is gone. Bounded
 * to [MAX_ENTRIES] with an LRU; a process restart empties it, and the caller
 * then falls back to launching the app.
 */
object ContentIntentRegistry {

    private const val MAX_ENTRIES = 200

    private val targets = BoundedLru<String, AlertOpenTarget>(MAX_ENTRIES)

    fun register(
        conversationKey: String,
        contentIntent: PendingIntent?,
        packageName: String,
    ) {
        if (conversationKey.isBlank()) return
        targets.put(conversationKey, AlertOpenTarget(contentIntent, packageName))
    }

    fun get(conversationKey: String): AlertOpenTarget? = targets.get(conversationKey)

    fun keys(): Set<String> = targets.keys()

    fun drop(conversationKey: String) = targets.remove(conversationKey)

    fun clear() = targets.clear()
}
