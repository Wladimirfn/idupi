package com.idupi.app.data.phone

/**
 * Which package the status report names as "in front" (agent direct actions
 * T1).
 *
 * The accessibility active window is the freshest truth: the owner's S24
 * reported `com.twitter.android` from UsageStats while WhatsApp was on screen,
 * and that stale value made the PC treat the owner's own send as foreign.
 * The window-event tracker is next, and UsageStats is the last resort. The
 * caller's own package is never reported, matching [UsageAggregation].
 */
object ForegroundPackagePolicy {

    fun choose(
        activeWindow: String?,
        tracker: String?,
        usage: String?,
        ownPackage: String?,
    ): String? = listOf(activeWindow, tracker, usage)
        .asSequence()
        .mapNotNull { it?.trim()?.takeIf { packageName -> packageName.isNotEmpty() } }
        .firstOrNull { it != ownPackage }
}
