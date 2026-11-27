package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Test

/** Decision order for opening an alert (alert actions follow-up). */
class AlertOpenPolicyTest {

    @Test
    fun `the cached content intent wins over every later source`() {
        assertEquals(
            AlertOpenSource.CACHED_INTENT,
            AlertOpenPolicy.choose(
                hasCachedIntent = true,
                hasActiveNotification = true,
                canStartTurn = true,
            ),
        )
    }

    @Test
    fun `the active notification comes before the turn and the launcher`() {
        assertEquals(
            AlertOpenSource.ACTIVE_NOTIFICATION,
            AlertOpenPolicy.choose(
                hasCachedIntent = false,
                hasActiveNotification = true,
                canStartTurn = true,
            ),
        )
    }

    @Test
    fun `the UI starts a turn before falling back to the launcher`() {
        assertEquals(
            AlertOpenSource.PHONE_TURN,
            AlertOpenPolicy.choose(
                hasCachedIntent = false,
                hasActiveNotification = false,
                canStartTurn = true,
            ),
        )
    }

    @Test
    fun `the command order stops at the launcher because the agent navigates`() {
        assertEquals(
            listOf(
                AlertOpenSource.CACHED_INTENT,
                AlertOpenSource.ACTIVE_NOTIFICATION,
                AlertOpenSource.LAUNCHER,
            ),
            AlertOpenPolicy.orderedSources(
                hasCachedIntent = true,
                hasActiveNotification = true,
                canStartTurn = false,
            ),
        )
        assertEquals(
            AlertOpenSource.LAUNCHER,
            AlertOpenPolicy.choose(
                hasCachedIntent = false,
                hasActiveNotification = false,
                canStartTurn = false,
            ),
        )
    }

    @Test
    fun `the launcher is always the last source`() {
        assertEquals(
            listOf(
                AlertOpenSource.CACHED_INTENT,
                AlertOpenSource.ACTIVE_NOTIFICATION,
                AlertOpenSource.PHONE_TURN,
                AlertOpenSource.LAUNCHER,
            ),
            AlertOpenPolicy.orderedSources(
                hasCachedIntent = true,
                hasActiveNotification = true,
                canStartTurn = true,
            ),
        )
        assertEquals(
            listOf(AlertOpenSource.LAUNCHER),
            AlertOpenPolicy.orderedSources(
                hasCachedIntent = false,
                hasActiveNotification = false,
                canStartTurn = false,
            ),
        )
    }
}
