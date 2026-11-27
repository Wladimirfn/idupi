package com.idupi.app.data.inbox

import android.app.PendingIntent

/** One captured notification's open target, keyed by conversation and notification. */
data class AlertOpenTarget(
    /** The notification's own content intent; null when the app had none. */
    val contentIntent: PendingIntent?,
    /** Package to launch when the content intent is gone (the launcher fallback). */
    val packageName: String,
    /** The child notification that supplied this intent. */
    val notificationKey: String,
    /** Android post time, used to keep the newest child per conversation. */
    val postTimeMillis: Long,
)

/**
 * In-memory cache of the notification content intents IDUPI captured (alert
 * actions T2 + follow-up), keyed by both the conversation (`app|conversation`)
 * and the source notification key.
 *
 * The notification listener registers every child notification's intent before
 * the shade policy can clear it, but never a group summary: those intents open
 * the app home. For one conversation the newest child wins; an older child
 * still remains available under its own notification key. Bounded to
 * [MAX_ENTRIES] with an LRU; a process restart empties it, and the caller then
 * falls back to the active notification or the app launcher.
 */
object ContentIntentRegistry {

    private const val MAX_ENTRIES = 200

    private val targets = BoundedLru<String, AlertOpenTarget>(MAX_ENTRIES)

    fun register(
        conversationKey: String,
        notificationKey: String,
        contentIntent: PendingIntent?,
        packageName: String,
        postTimeMillis: Long,
        isGroupSummary: Boolean,
    ) {
        val candidate = NotificationOpenCandidate(
            conversationKey = conversationKey.trim(),
            notificationKey = notificationKey.trim(),
            packageName = packageName,
            postTimeMillis = postTimeMillis,
            isGroupSummary = isGroupSummary,
            hasContentIntent = contentIntent != null,
        )
        if (!NotificationOpenTargetPolicy.shouldCache(candidate)) return

        val target = AlertOpenTarget(
            contentIntent = contentIntent,
            packageName = packageName,
            notificationKey = candidate.notificationKey,
            postTimeMillis = postTimeMillis,
        )
        // The exact notification key always keeps its own intent; the
        // conversation key only moves forward to a newer child.
        targets.put(candidate.notificationKey, target)
        val existing = targets.get(candidate.conversationKey)
        if (NotificationOpenTargetPolicy.isNewest(postTimeMillis, existing?.postTimeMillis)) {
            targets.put(candidate.conversationKey, target)
        }
    }

    fun get(key: String): AlertOpenTarget? = targets.get(key)

    fun keys(): Set<String> = targets.keys()

    fun drop(key: String) = targets.remove(key)

    fun clear() = targets.clear()
}
