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
 * R9e: who took the decision. [AI] means the intent router understood the
 * prompt; [FALLBACK] means the deterministic policies decided because the
 * router returned nothing. Logged as one word, never mixed with the words.
 */
internal enum class IduCarVoiceSource(val token: String) {
    AI("ai"),
    FALLBACK("fallback"),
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

    /**
     * Log body: the decision, its source and elapsed milliseconds, nothing
     * else. R10g: a COMMAND also carries its fixed wire name
     * (`name=vehicle_briefing`), never the driver's words, so the log tells
     * which command ran. The name is ignored for other decisions, and callers
     * only pass [CarVoiceCommandIntent.wireName] values.
     */
    fun logLine(
        decision: IduCarVoiceDecision,
        elapsedMs: Long,
        source: IduCarVoiceSource,
        commandName: String? = null,
    ): String = buildString {
        append("decision=").append(decision.name)
        val name = commandName?.trim()
        if (decision == IduCarVoiceDecision.COMMAND && !name.isNullOrEmpty()) {
            append(" name=").append(name)
        }
        append(" via=").append(source.token)
        append(" elapsedMs=").append(elapsedMs.coerceAtLeast(0L))
    }
}
