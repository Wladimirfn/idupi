package com.idupi.app.ui.iducar

/** How a TTS utterance ended, as far as auto-dismissing a spoken alert matters. */
internal enum class IduCarUtteranceOutcome {
    COMPLETED,
    STOPPED,
    ERROR,
}

/**
 * Only a fully completed utterance may auto-dismiss the spoken alert. An
 * interruption (steering button, a new utterance, session end) or an engine
 * error leaves the alert in the list; the id is still recorded as heard.
 */
internal object IduCarUtterancePolicy {
    fun shouldDismiss(outcome: IduCarUtteranceOutcome): Boolean =
        outcome == IduCarUtteranceOutcome.COMPLETED
}
