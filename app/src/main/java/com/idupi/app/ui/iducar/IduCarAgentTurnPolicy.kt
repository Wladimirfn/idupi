package com.idupi.app.ui.iducar

/**
 * R10h: the wait experience of one car agent turn, kept pure so the copy and
 * the log shape are unit-tested without the cockpit.
 *
 * While the PC agent thinks, the banner shows "Pensando…" and then the elapsed
 * time and the step count. After [SLOW_NOTICE_AFTER_MS] the phone says
 * [SLOW_NOTICE_REPLY] once, so a long reasoning turn explains itself instead of
 * looking stuck. The log lines carry fixed tokens and numbers only: never the
 * driver's words, the answer or a destination.
 */
internal object IduCarAgentTurnBanner {

    const val THINKING = "Pensando…"

    const val SLOW_NOTICE_AFTER_MS = 6_000L

    const val SLOW_NOTICE_REPLY = "Lo estoy pensando; te aviso cuando tenga la respuesta."

    /**
     * "Pensando · 40 s · 2 pasos". The step segment appears only when the PC
     * reported steps; singular and plural stay natural in neutral Spanish.
     */
    fun progress(elapsedMs: Long, steps: Int): String {
        val seconds = (elapsedMs.coerceAtLeast(0L) / 1000L)
        val base = "Pensando · $seconds s"
        if (steps <= 0) return base
        val word = if (steps == 1) "paso" else "pasos"
        return "$base · $steps $word"
    }
}

/** R10h: the content-free agent turn log lines. */
internal object IduCarAgentTurnLog {

    fun started(): String = "agent turn: started"

    fun done(outcome: String, elapsedMs: Long, steps: Int): String =
        "agent turn: done outcome=${outcome.trim()}" +
            " elapsedMs=${elapsedMs.coerceAtLeast(0L)}" +
            " steps=${steps.coerceAtLeast(0)}"
}
