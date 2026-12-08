package com.idupi.app.data.car

import com.idupi.app.domain.model.PhoneAgentTurn
import com.idupi.app.domain.model.PhoneAgentTurnStep
import org.junit.Assert.assertEquals
import org.junit.Test

class PcTurnLivenessPolicyTest {

    private class FakeClock {
        var elapsedMs: Long = 100_000L
        var wallMs: Long = 1_700_000_000_000L

        fun advance(ms: Long) {
            elapsedMs += ms
            wallMs += ms
        }
    }

    private val clock = FakeClock()
    private val policy = PcTurnLivenessPolicy(
        elapsedClock = { clock.elapsedMs },
        wallClock = { clock.wallMs },
    )

    private fun turn(
        createdAt: String = iso(clock.wallMs),
        updatedAt: String = iso(clock.wallMs),
        lastActivityAt: String = iso(clock.wallMs),
        stepAt: String? = null,
    ) = PhoneAgentTurn(
        id = "pat-000000000001",
        status = "running",
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastActivityAt = lastActivityAt,
        steps = stepAt?.let { listOf(PhoneAgentTurnStep(at = it)) }.orEmpty(),
    )

    private fun iso(ms: Long): String = java.time.Instant.ofEpochMilli(ms).toString()

    @Test
    fun `a young turn continues and a silent one stalls at sixty seconds`() {
        val session = policy.start()
        val started = turn()

        clock.advance(59_999)
        assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(started))

        clock.advance(1)
        assertEquals(PcTurnLivenessPolicy.Decision.STALLED, session.decide(started))
    }

    @Test
    fun `fresh activity keeps the wait alive past the stall threshold`() {
        val session = policy.start()
        var current = turn()

        repeat(6) {
            clock.advance(30_000)
            current = current.copy(lastActivityAt = iso(clock.wallMs))
            assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(current))
        }
    }

    @Test
    fun `updatedAt the last step or createdAt each count as a sign of life`() {
        val session = policy.start()
        clock.advance(50_000)

        val byUpdate = turn(
            createdAt = iso(clock.wallMs - 50_000),
            updatedAt = iso(clock.wallMs - 5_000),
            lastActivityAt = iso(clock.wallMs - 50_000),
        )
        assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(byUpdate))

        clock.advance(30_000)
        val byStep = turn(
            createdAt = iso(clock.wallMs - 80_000),
            updatedAt = iso(clock.wallMs - 80_000),
            lastActivityAt = iso(clock.wallMs - 80_000),
            stepAt = iso(clock.wallMs - 10_000),
        )
        assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(byStep))

        clock.advance(15_000)
        val byCreation = turn(
            createdAt = iso(clock.wallMs - 20_000),
            updatedAt = "",
            lastActivityAt = "",
        )
        assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(byCreation))

        val empty = PhoneAgentTurn(id = "pat-000000000002", status = "running")
        assertEquals(PcTurnLivenessPolicy.Decision.STALLED, session.decide(empty))
    }

    @Test
    fun `the absolute cap wins even with fresh activity`() {
        val session = policy.start()

        clock.advance(PcTurnLivenessPolicy.TURN_CAP_MS)
        val lively = turn(lastActivityAt = iso(clock.wallMs - 1_000))
        assertEquals(PcTurnLivenessPolicy.Decision.CAPPED, session.decide(lively))
    }

    @Test
    fun `a future server timestamp clamps to zero and the cap still applies`() {
        val session = policy.start()
        clock.advance(30_000)
        val skewed = turn(lastActivityAt = iso(clock.wallMs + 600_000))
        assertEquals(PcTurnLivenessPolicy.Decision.CONTINUE, session.decide(skewed))

        clock.advance(PcTurnLivenessPolicy.TURN_CAP_MS)
        assertEquals(PcTurnLivenessPolicy.Decision.CAPPED, session.decide(skewed))
    }

    @Test
    fun `the defaults mirror the server timeout and a sixty second stall`() {
        assertEquals(60_000L, PcTurnLivenessPolicy.STALL_MS)
        assertEquals(10 * 60 * 1000L, PcTurnLivenessPolicy.TURN_CAP_MS)
    }
}
