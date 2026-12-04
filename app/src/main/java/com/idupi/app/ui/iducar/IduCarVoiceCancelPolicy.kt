package com.idupi.app.ui.iducar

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

    /** The host itself is going away (Activity destroy). */
    LIFECYCLE("lifecycle"),

    /** Anything else the cockpit cancels. */
    OTHER("other");

    /** A deliberate action of the driver: it may replace an in-flight route. */
    val isUserIntent: Boolean
        get() = this == ORB_TAP || this == SWIPE || this == NEW_PROMPT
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

    fun shouldCancelNavigation(reason: IduCarVoiceCancelReason): Boolean = reason.isUserIntent

    fun logLine(reason: IduCarVoiceCancelReason): String =
        "voice job cancelled: reason=${reason.wire}"
}
