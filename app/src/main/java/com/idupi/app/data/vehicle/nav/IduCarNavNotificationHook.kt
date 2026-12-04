package com.idupi.app.data.vehicle.nav

import android.app.Notification
import android.content.Context
import android.service.notification.StatusBarNotification

/**
 * Glue between the inbox notification listener and the navigation guidance.
 *
 * Kept outside the listener so that file only gains two small calls: the
 * listener is already large and it must never crash, so every failure here is
 * swallowed before it reaches the system callback.
 */
internal object IduCarNavNotificationHook {

    /**
     * Records and publishes a navigation post. Returns true when the post was
     * handled as navigation, so the caller must not capture it as inbox mail.
     */
    fun handlePosted(
        context: Context,
        sbn: StatusBarNotification,
        nowElapsedMillis: Long,
    ): Boolean {
        val snapshot = snapshotOf(sbn)
        if (!IduCarNavRecorderPolicy.shouldRecord(snapshot.packageName, snapshot.category)) {
            return false
        }
        val turn = IduCarNavNotificationParser.parse(snapshot, nowElapsedMillis)
        val notification = sbn.notification
        runCatching {
            IduCarNavNotificationRecorder.get(context).record(
                notification = snapshot,
                channelId = notification?.channelId,
                hasLargeIcon = notification?.largeIcon != null,
                turn = turn,
                event = IduCarNavRecorderPolicy.EVENT_POSTED,
            )
        }
        turn?.let { IduCarNavGuidanceBus.publish(it) }
        return true
    }

    /**
     * Clears the source and records the removal. A Waze or Google Maps
     * notification that leaves the shade means guidance must stop showing even
     * when the app kept a stale reading in the bus.
     */
    fun handleRemoved(
        context: Context,
        sbn: StatusBarNotification,
        nowElapsedMillis: Long,
    ) {
        val snapshot = snapshotOf(sbn)
        if (!IduCarNavRecorderPolicy.shouldRecord(snapshot.packageName, snapshot.category)) {
            return
        }
        IduCarNavNotificationParser.sourceOf(snapshot.packageName)?.let { source ->
            IduCarNavGuidanceBus.clear(source, nowElapsedMillis)
        }
        val notification = sbn.notification
        runCatching {
            IduCarNavNotificationRecorder.get(context).record(
                notification = snapshot,
                channelId = notification?.channelId,
                hasLargeIcon = notification?.largeIcon != null,
                turn = IduCarNavNotificationParser.parse(snapshot, nowElapsedMillis),
                event = IduCarNavRecorderPolicy.EVENT_REMOVED,
            )
        }
    }

    private fun snapshotOf(sbn: StatusBarNotification): IduCarNavNotification {
        val notification = sbn.notification
        val extras = notification?.extras
        return IduCarNavNotification(
            packageName = sbn.packageName ?: "",
            category = notification?.category,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            subText = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            infoText = extras?.getCharSequence(Notification.EXTRA_INFO_TEXT)?.toString(),
            ongoing = sbn.isOngoing,
        )
    }
}
