package com.idupi.app.data.inbox

/** Where the "Abrir" / `open-alert` path found the target, in preference order. */
enum class AlertOpenSource { CACHED_INTENT, ACTIVE_NOTIFICATION, LAUNCHER }

/**
 * Pure decision order for opening an alert (alert actions follow-up):
 *
 * 1. the cached notification content intent (process-local, exact thread);
 * 2. the notification still in the shade, through the listener;
 * 3. launching the source app.
 *
 * Opening an alert is navigation, not an agent interaction: there is no
 * phone-agent turn in this path. The UI starts the app and explains the
 * fallback when the original alert is gone; the `open-alert` phone command
 * uses the same order.
 */
object AlertOpenPolicy {

    fun choose(
        hasCachedIntent: Boolean,
        hasActiveNotification: Boolean,
    ): AlertOpenSource = when {
        hasCachedIntent -> AlertOpenSource.CACHED_INTENT
        hasActiveNotification -> AlertOpenSource.ACTIVE_NOTIFICATION
        else -> AlertOpenSource.LAUNCHER
    }

    /** Every source to try, in order; [AlertOpenSource.LAUNCHER] is always last. */
    fun orderedSources(
        hasCachedIntent: Boolean,
        hasActiveNotification: Boolean,
    ): List<AlertOpenSource> = buildList {
        if (hasCachedIntent) add(AlertOpenSource.CACHED_INTENT)
        if (hasActiveNotification) add(AlertOpenSource.ACTIVE_NOTIFICATION)
        add(AlertOpenSource.LAUNCHER)
    }
}
