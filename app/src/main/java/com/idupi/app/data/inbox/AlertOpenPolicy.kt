package com.idupi.app.data.inbox

/** Where the "Abrir" / `open-alert` path found the target, in preference order. */
enum class AlertOpenSource { CACHED_INTENT, ACTIVE_NOTIFICATION, PHONE_TURN, LAUNCHER }

/**
 * Pure decision order for opening an alert (alert actions follow-up):
 *
 * 1. the cached notification content intent (process-local, exact thread);
 * 2. the notification still in the shade, through the listener;
 * 3. a phone-agent owner turn that navigates to the conversation (UI only);
 * 4. launching the source app.
 *
 * The `open-alert` phone command stops before the turn: the agent itself
 * navigates, so its order is cached, active, launcher.
 */
object AlertOpenPolicy {

    fun choose(
        hasCachedIntent: Boolean,
        hasActiveNotification: Boolean,
        canStartTurn: Boolean,
    ): AlertOpenSource = when {
        hasCachedIntent -> AlertOpenSource.CACHED_INTENT
        hasActiveNotification -> AlertOpenSource.ACTIVE_NOTIFICATION
        canStartTurn -> AlertOpenSource.PHONE_TURN
        else -> AlertOpenSource.LAUNCHER
    }

    /** Every source to try, in order; [AlertOpenSource.LAUNCHER] is always last. */
    fun orderedSources(
        hasCachedIntent: Boolean,
        hasActiveNotification: Boolean,
        canStartTurn: Boolean,
    ): List<AlertOpenSource> = buildList {
        if (hasCachedIntent) add(AlertOpenSource.CACHED_INTENT)
        if (hasActiveNotification) add(AlertOpenSource.ACTIVE_NOTIFICATION)
        if (canStartTurn) add(AlertOpenSource.PHONE_TURN)
        add(AlertOpenSource.LAUNCHER)
    }
}
