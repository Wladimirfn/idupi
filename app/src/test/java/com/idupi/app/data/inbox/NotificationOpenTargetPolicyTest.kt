package com.idupi.app.data.inbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content-intent selection: summaries never, newest child wins (alert actions follow-up). */
class NotificationOpenTargetPolicyTest {

    private fun candidate(
        conversationKey: String = "whatsapp|Gustavo",
        notificationKey: String = "0|com.whatsapp|1",
        postTimeMillis: Long = 1_000L,
        isGroupSummary: Boolean = false,
        hasContentIntent: Boolean = true,
    ) = NotificationOpenCandidate(
        conversationKey = conversationKey,
        notificationKey = notificationKey,
        packageName = "com.whatsapp",
        postTimeMillis = postTimeMillis,
        isGroupSummary = isGroupSummary,
        hasContentIntent = hasContentIntent,
    )

    @Test
    fun `a group summary is never cached`() {
        assertFalse(NotificationOpenTargetPolicy.shouldCache(candidate(isGroupSummary = true)))
    }

    @Test
    fun `a child without a content intent is not cached`() {
        assertFalse(NotificationOpenTargetPolicy.shouldCache(candidate(hasContentIntent = false)))
    }

    @Test
    fun `a child with a content intent is cached`() {
        assertTrue(NotificationOpenTargetPolicy.shouldCache(candidate()))
    }

    @Test
    fun `the newest child wins the conversation key`() {
        assertTrue(NotificationOpenTargetPolicy.isNewest(2_000L, null))
        assertTrue(NotificationOpenTargetPolicy.isNewest(2_000L, 1_000L))
        assertTrue(NotificationOpenTargetPolicy.isNewest(1_000L, 1_000L))
        assertFalse(NotificationOpenTargetPolicy.isNewest(1_000L, 2_000L))
    }

    @Test
    fun `blank conversation or notification keys are not cached`() {
        assertFalse(NotificationOpenTargetPolicy.shouldCache(candidate(conversationKey = " ")))
        assertFalse(NotificationOpenTargetPolicy.shouldCache(candidate(notificationKey = "")))
    }
}
