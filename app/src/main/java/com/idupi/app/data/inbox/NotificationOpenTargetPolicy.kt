package com.idupi.app.data.inbox

/**
 * One notification's fitness for the content-intent cache (alert actions
 * follow-up), as plain values so the selection is testable without Android.
 */
data class NotificationOpenCandidate(
    val conversationKey: String,
    val notificationKey: String,
    val packageName: String,
    val postTimeMillis: Long,
    val isGroupSummary: Boolean,
    val hasContentIntent: Boolean,
)

/**
 * Selection rule for the cached content intent:
 *
 * - a group summary is never cached: its intent opens the app home, not the
 *   conversation;
 * - only a notification that actually has a content intent can be cached;
 * - among children of the same conversation the newest one wins, so "Abrir"
 *   reaches the latest thread state rather than an older card.
 */
object NotificationOpenTargetPolicy {

    fun shouldCache(candidate: NotificationOpenCandidate): Boolean =
        !candidate.isGroupSummary &&
            candidate.hasContentIntent &&
            candidate.conversationKey.isNotBlank() &&
            candidate.notificationKey.isNotBlank()

    fun isNewest(candidatePostTimeMillis: Long, existingPostTimeMillis: Long?): Boolean =
        existingPostTimeMillis == null || candidatePostTimeMillis >= existingPostTimeMillis
}
