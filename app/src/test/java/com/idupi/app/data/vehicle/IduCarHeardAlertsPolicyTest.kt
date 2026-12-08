package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarHeardAlertsPolicyTest {

    @Test
    fun `an id is announced once and deduped across sessions`() {
        var now = 1_000L
        val firstSession = IduCarHeardAlertsPolicy { now }
        assertTrue(firstSession.shouldAnnounce("notice-1"))
        firstSession.markAnnounced("notice-1")

        val persisted = firstSession.snapshot()

        now = 2_000L
        val secondSession = IduCarHeardAlertsPolicy { now }
        secondSession.restore(persisted)

        assertFalse(secondSession.shouldAnnounce("notice-1"))
        assertTrue(secondSession.shouldAnnounce("notice-2"))
    }

    @Test
    fun `entries older than seven days are pruned`() {
        var now = 1_000L
        val policy = IduCarHeardAlertsPolicy { now }
        policy.restore(
            listOf(
                HeardAlert("old", now - IduCarHeardAlertsPolicy.RETENTION_MILLIS - 1),
                HeardAlert("fresh", now - IduCarHeardAlertsPolicy.RETENTION_MILLIS + 1),
            ),
        )
        assertEquals(listOf("fresh"), policy.snapshot().map { it.id })
        assertTrue(policy.shouldAnnounce("old"))
        assertFalse(policy.shouldAnnounce("fresh"))
    }

    @Test
    fun `the list is bounded to the newest two hundred ids`() {
        var now = 1_000L
        val policy = IduCarHeardAlertsPolicy { now }
        repeat(250) { index ->
            now += 1_000L
            policy.markAnnounced("notice-$index")
        }
        val snapshot = policy.snapshot()
        assertEquals(IduCarHeardAlertsPolicy.MAX_ENTRIES, snapshot.size)
        assertFalse(snapshot.any { it.id == "notice-0" })
        assertTrue(snapshot.any { it.id == "notice-249" })
    }

    @Test
    fun `re-marking one id keeps a single latest entry`() {
        var now = 1_000L
        val policy = IduCarHeardAlertsPolicy { now }
        policy.markAnnounced("notice-1")
        now = 9_000L
        policy.markAnnounced("notice-1")
        val snapshot = policy.snapshot()
        assertEquals(1, snapshot.size)
        assertEquals(9_000L, snapshot.single().spokenAtMillis)
    }

    @Test
    fun `blank ids are never tracked`() {
        val policy = IduCarHeardAlertsPolicy { 1_000L }
        assertFalse(policy.shouldAnnounce(""))
        policy.markAnnounced("")
        assertTrue(policy.snapshot().isEmpty())
    }
}
