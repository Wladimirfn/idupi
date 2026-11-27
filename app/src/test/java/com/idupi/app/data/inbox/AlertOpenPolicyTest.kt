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
            ),
        )
    }

    @Test
    fun `the active notification comes before the launcher`() {
        assertEquals(
            AlertOpenSource.ACTIVE_NOTIFICATION,
            AlertOpenPolicy.choose(
                hasCachedIntent = false,
                hasActiveNotification = true,
            ),
        )
    }

    @Test
    fun `with neither intent the app launches`() {
        assertEquals(
            AlertOpenSource.LAUNCHER,
            AlertOpenPolicy.choose(
                hasCachedIntent = false,
                hasActiveNotification = false,
            ),
        )
    }

    @Test
    fun `the launcher is always the last source`() {
        assertEquals(
            listOf(
                AlertOpenSource.CACHED_INTENT,
                AlertOpenSource.ACTIVE_NOTIFICATION,
                AlertOpenSource.LAUNCHER,
            ),
            AlertOpenPolicy.orderedSources(
                hasCachedIntent = true,
                hasActiveNotification = true,
            ),
        )
        assertEquals(
            listOf(AlertOpenSource.LAUNCHER),
            AlertOpenPolicy.orderedSources(
                hasCachedIntent = false,
                hasActiveNotification = false,
            ),
        )
    }
}
