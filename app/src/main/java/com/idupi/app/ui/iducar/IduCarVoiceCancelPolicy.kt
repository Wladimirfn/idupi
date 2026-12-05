package com.idupi.app.ui.iducar

import com.idupi.app.data.phone.offline.OfflineAssistantPolicy

/**
 * R9a: why a voice job was cancelled. The log prints only the wire value, so
 * the owner's words and the destination never reach logcat.
 */
internal enum class IduCarVoiceCancelReason(val wire: String) {
    /** A tap on the voice orb while a request was running. */
    ORB_TAP("orb-tap"),

    /** A dock swipe, the second gesture R7d wired to cancel. */
    SWIPE("swipe"),

    /** A new prompt, or a new destination, replacing the previous request. */
    NEW_PROMPT("new-prompt"),

    /**
     * R10h: an explicit assistant cancel phrase ("cancela", "olvídalo",
     * "detente") that names no navigation.
     */
    CANCEL_PHRASE("cancel-phrase"),

    /** The host itself is going away (Activity destroy). */
    LIFECYCLE("lifecycle"),

    /** Anything else the cockpit cancels. */
    OTHER("other");

    /** A deliberate action of the driver: it may replace an in-flight route. */
    val isUserIntent: Boolean
        get() = this == ORB_TAP || this == SWIPE || this == NEW_PROMPT || this == CANCEL_PHRASE
}

/**
 * R9a: one started navigation must not die because of an event unrelated to
 * it. A destination search runs for 2-10 s (Nominatim, Photon or Google
 * Places, then OSRM), and the old code cancelled the whole job from every
 * voice entry point and from the host release, silently, before `navigateTo`.
 *
 * A user cancel or a new prompt may replace the route. A lifecycle (or
 * unknown) cancel may stop the assistant work, but a navigation job that is
 * already running stays until it hands off to the navigation app.
 */
internal object IduCarVoiceCancelPolicy {

    /**
     * R10h: exact phrases that cancel a running assistant turn. They are
     * matched on the normalized text only, so a normal sentence that happens
     * to contain "cancela" (for example a new question) never matches.
     */
    private val ASSISTANT_CANCEL_PHRASES = setOf(
        "cancela",
        "cancelalo",
        "cancelala",
        "cancela eso",
        "cancela esto",
        "cancela la pregunta",
        "olvidalo",
        "olvidala",
        "olvida eso",
        "olvidalo todo",
        "detente",
        "detente ya",
        "deten",
        "deten eso",
        "basta",
    )

    fun shouldCancelNavigation(reason: IduCarVoiceCancelReason): Boolean = reason.isUserIntent

    /** R10h: true only for one of the fixed assistant cancel phrases. */
    fun isAssistantCancel(prompt: String): Boolean =
        OfflineAssistantPolicy.normalize(prompt) in ASSISTANT_CANCEL_PHRASES

    fun logLine(reason: IduCarVoiceCancelReason): String =
        "voice job cancelled: reason=${reason.wire}"
}
