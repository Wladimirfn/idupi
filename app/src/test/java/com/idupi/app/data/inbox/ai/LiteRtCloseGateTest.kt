package com.idupi.app.data.inbox.ai

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteRtCloseGateTest {

    @Test
    fun `callbacks are allowed until the handle closes`() {
        val gate = LiteRtCloseGate()
        assertTrue(gate.callbacksAllowed())
        gate.markClosed()
        assertFalse(gate.callbacksAllowed())
    }

    @Test
    fun `a terminal callback releases the close wait`() {
        val gate = LiteRtCloseGate()
        gate.requestCancel()
        gate.onTerminalCallback()
        assertTrue(gate.awaitTerminal(500L))
    }

    @Test
    fun `the close wait times out when the native callback stays silent`() {
        val gate = LiteRtCloseGate()
        gate.requestCancel()
        assertFalse(gate.awaitTerminal(20L))
    }

    @Test
    fun `an already elapsed wait returns without blocking`() {
        val gate = LiteRtCloseGate()
        assertFalse(gate.awaitTerminal(0L))
        gate.onTerminalCallback()
        assertTrue(gate.awaitTerminal(0L))
    }

    @Test
    fun `the cancel flag is visible to the closer`() {
        val gate = LiteRtCloseGate()
        assertFalse(gate.isCancelRequested())
        gate.requestCancel()
        assertTrue(gate.isCancelRequested())
    }

    @Test
    fun `the default grace is about three seconds`() {
        assertTrue(LiteRtCloseGate.DEFAULT_TIMEOUT_MS in 2_000L..4_000L)
    }
}
