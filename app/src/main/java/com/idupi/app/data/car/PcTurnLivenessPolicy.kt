package com.idupi.app.data.car

import android.os.SystemClock
import com.idupi.app.domain.model.PhoneAgentTurn
import java.time.Instant

/**
 * R10h: decides whether a started PC agent turn is still worth waiting for.
 *
 * The car used to cut every assistant turn at a fixed 90 s, which truncated
 * big reasoning models. The idu-pi worker model instead waits while the worker
 * shows signs of life and only gives up when it goes silent. This policy is
 * that rule, pure and clock-injected:
 *
 * - [Decision.CAPPED]: the turn reached the absolute cap, which mirrors the
 *   server's own turn timeout ([TURN_CAP_MS] = `DEFAULT_PHONE_TURN_TIMEOUT_MS`,
 *   10 minutes). Nothing can produce an answer after the server killed it.
 * - [Decision.STALLED]: the newest signal (last activity, `updatedAt`, last
 *   step, or the turn's own creation) is older than [STALL_MS] (60 s). The
 *   agent child stopped emitting anything, so the caller cancels it remotely.
 * - [Decision.CONTINUE]: the turn is alive or young enough to keep waiting.
 *
 * Server timestamps are wall clock (ISO) and may be skewed against the phone,
 * so they are only used for the idle age; a timestamp in the future clamps the
 * age to zero and keeps waiting, and the monotonic elapsed time still enforces
 * the cap. Nothing here reads the turn's words or answer.
 */
internal class PcTurnLivenessPolicy(
    private val elapsedClock: () -> Long = { SystemClock.elapsedRealtime() },
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val stallMs: Long = STALL_MS,
    private val capMs: Long = TURN_CAP_MS,
) {

    enum class Decision {
        CONTINUE,
        STALLED,
        CAPPED,
    }

    /** One wait session: the clock values captured when the turn started. */
    inner class Session internal constructor(
        private val startedElapsedMs: Long,
        private val startedWallMs: Long,
    ) {

        fun decide(turn: PhoneAgentTurn?): Decision {
            val elapsedMs = elapsedClock() - startedElapsedMs
            if (elapsedMs >= capMs) return Decision.CAPPED
            return if (idleMs(turn) >= stallMs) Decision.STALLED else Decision.CONTINUE
        }

        /**
         * Age of the newest liveness signal, in wall-clock milliseconds. A
         * missing or unparseable turn falls back to the phone-side start, and
         * a future timestamp (clock skew) never reads as a negative age.
         */
        fun idleMs(turn: PhoneAgentTurn?): Long {
            val latest = latestSignalWallMs(turn) ?: startedWallMs
            return (wallClock() - latest).coerceAtLeast(0L)
        }
    }

    fun start(): Session = Session(elapsedClock(), wallClock())

    companion object {

        /** Silence this long means the agent stopped working, not thinking. */
        const val STALL_MS = 60_000L

        /** Mirrors the server's `DEFAULT_PHONE_TURN_TIMEOUT_MS` (10 minutes). */
        const val TURN_CAP_MS = 10 * 60 * 1000L

        /**
         * Newest server timestamp that proves life: lastActivityAt,
         * updatedAt, the last step, or createdAt. Null when none parses.
         */
        fun latestSignalWallMs(turn: PhoneAgentTurn?): Long? {
            if (turn == null) return null
            val candidates = buildList {
                parseIso(turn.lastActivityAt)?.let(::add)
                parseIso(turn.updatedAt)?.let(::add)
                parseIso(turn.createdAt)?.let(::add)
                turn.steps.forEach { step -> parseIso(step.at)?.let(::add) }
            }
            return candidates.maxOrNull()
        }

        private fun parseIso(raw: String?): Long? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
        }
    }
}
