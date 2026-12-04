package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarNavVoiceCommand

/**
 * R7d: the one routing decision taken for a spoken cockpit prompt. The routing
 * log prints this kind plus the elapsed time only, so the owner's words and
 * destination never reach logcat.
 *
 * R8b: [ASSISTANT] is a free-form question for the assistant; the coordinator
 * tries the PC first and falls back to the on-device model. It used to be
 * called OFFLINE, which read as if the PC were never involved.
 */
internal enum class IduCarVoiceDecision {
    NAV_ROUTE,
    NAV_CANCEL,
    COMMAND,
    MEDIA,
    BRIDGE,
    ASSISTANT,
}

/**
 * Pure mapping from the already-parsed intents to the cockpit decision.
 * It never sees the spoken text, which keeps the log leak-free by construction.
 */
internal object IduCarVoiceRoutePolicy {

    fun classify(
        nav: IduCarNavVoiceCommand?,
        hasCommandIntent: Boolean,
        hasMediaIntent: Boolean,
        bridgeReady: Boolean,
    ): IduCarVoiceDecision = when {
        nav is IduCarNavVoiceCommand.Navigate -> IduCarVoiceDecision.NAV_ROUTE
        nav is IduCarNavVoiceCommand.Cancel -> IduCarVoiceDecision.NAV_CANCEL
        hasCommandIntent -> IduCarVoiceDecision.COMMAND
        hasMediaIntent -> IduCarVoiceDecision.MEDIA
        bridgeReady -> IduCarVoiceDecision.BRIDGE
        else -> IduCarVoiceDecision.ASSISTANT
    }

    /** Log body: the decision and elapsed milliseconds, nothing else. */
    fun logLine(decision: IduCarVoiceDecision, elapsedMs: Long): String =
        "decision=${decision.name} elapsedMs=${elapsedMs.coerceAtLeast(0L)}"
}
