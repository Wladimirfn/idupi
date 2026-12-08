package com.idupi.app.data.car

import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * R7f: the cancel decision and the fire-and-forget plumbing around it.
 *
 * The coordinator fires the remote cancel only when the poll ended without a
 * terminal status (the 90 s budget expired or the cockpit job was cancelled).
 * [CarPcTurnCanceller] turns the client result into the logged word and never
 * throws.
 */
class CarPcCancelPolicyTest {

    @Test
    fun `a timed out turn is cancelled`() {
        assertTrue(CarPcCancelPolicy.shouldCancel(CarPcPollEnd.TIMED_OUT))
    }

    @Test
    fun `a cancelled cockpit job cancels the turn`() {
        assertTrue(CarPcCancelPolicy.shouldCancel(CarPcPollEnd.CANCELLED))
    }

    @Test
    fun `a done or already ended turn is never cancelled`() {
        assertFalse(CarPcCancelPolicy.shouldCancel(CarPcPollEnd.ANSWERED))
        assertFalse(CarPcCancelPolicy.shouldCancel(CarPcPollEnd.TURN_ENDED))
    }

    @Test
    fun `a sent cancel logs sent`() = runTest {
        val ids = mutableListOf<String>()
        val lines = mutableListOf<String>()
        val canceller = CarPcTurnCanceller(
            cancelTurn = { id ->
                ids += id
                true
            },
            log = { lines += it },
        )

        val outcome = canceller.fire("pat-abcdef123456")

        assertEquals("sent", outcome)
        assertEquals(listOf("pat-abcdef123456"), ids)
        assertEquals(listOf("pc turn cancel: sent"), lines)
    }

    @Test
    fun `a server without the route logs unsupported`() = runTest {
        val lines = mutableListOf<String>()
        val canceller = CarPcTurnCanceller(
            cancelTurn = { false },
            log = { lines += it },
        )

        assertEquals("unsupported", canceller.fire("pat-abcdef123456"))
        assertEquals(listOf("pc turn cancel: unsupported"), lines)
    }

    @Test
    fun `a thrown cancel logs failed and never escapes`() = runTest {
        val lines = mutableListOf<String>()
        val canceller = CarPcTurnCanceller(
            cancelTurn = { error("network down") },
            log = { lines += it },
        )

        assertEquals("failed", canceller.fire("pat-abcdef123456"))
        assertEquals(listOf("pc turn cancel: failed"), lines)
    }

    @Test
    fun `a cancel stuck past the budget logs failed`() = runTest {
        val lines = mutableListOf<String>()
        val canceller = CarPcTurnCanceller(
            cancelTurn = {
                delay(10_000)
                true
            },
            log = { lines += it },
            budgetMs = 50,
        )

        assertEquals("failed", canceller.fire("pat-abcdef123456"))
        assertEquals(listOf("pc turn cancel: failed"), lines)
    }

    @Test
    fun `the log never carries the turn prompt`() = runTest {
        val lines = mutableListOf<String>()
        val canceller = CarPcTurnCanceller(
            cancelTurn = { true },
            log = { lines += it },
        )

        canceller.fire("pat-abcdef123456")

        val joined = lines.joinToString("\n")
        assertEquals("pc turn cancel: sent", joined)
        assertFalse(joined.contains("pat-abcdef123456"))
    }
}
