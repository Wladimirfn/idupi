package com.idupi.app.data.inbox

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * One-tap "open the original notification" path (alert actions T2 + follow-up).
 *
 * Order: cached content intent, the notification still in the shade, then the
 * source app's launcher. The UI adds a phone-agent owner turn before the
 * launcher; the `open-alert` phone command stops at the launcher because the
 * agent itself navigates. The Android 14+ background-activity-start opt-in is
 * attached to every PendingIntent send, so the accessibility-service path is
 * allowed when the platform permits it and the foreground Alertas button
 * always is.
 */
object AlertOpener {

    /** Cached → active notification → launcher (the `open-alert` command order). */
    fun open(
        context: Context,
        conversationKey: String?,
        packageName: String?,
        notificationKey: String? = null,
    ): Boolean {
        val app = context.applicationContext
        val cached = cachedTarget(conversationKey)
        val active = activeIntent(notificationKey, conversationKey)
        val sources = AlertOpenPolicy.orderedSources(
            hasCachedIntent = cached?.contentIntent != null,
            hasActiveNotification = active != null,
            canStartTurn = false,
        )
        for (source in sources) {
            when (source) {
                AlertOpenSource.CACHED_INTENT -> {
                    val intent = cached?.contentIntent
                    if (intent != null && sendContentIntent(app, intent)) return true
                }
                AlertOpenSource.ACTIVE_NOTIFICATION -> {
                    if (active != null && sendContentIntent(app, active)) return true
                }
                AlertOpenSource.LAUNCHER -> {
                    val target = packageName?.takeIf { it.isNotBlank() }
                        ?: cached?.packageName?.takeIf { it.isNotBlank() }
                    return launchPackage(app, target)
                }
                AlertOpenSource.PHONE_TURN -> Unit
            }
        }
        return false
    }

    /**
     * The UI part of the order: cached or active notification only. False means
     * the caller starts the navigation turn (and launches the app immediately).
     */
    fun openExisting(
        context: Context,
        conversationKey: String?,
        notificationKey: String? = null,
    ): Boolean {
        val app = context.applicationContext
        val cached = cachedTarget(conversationKey)
        val active = activeIntent(notificationKey, conversationKey)
        val sources = AlertOpenPolicy.orderedSources(
            hasCachedIntent = cached?.contentIntent != null,
            hasActiveNotification = active != null,
            canStartTurn = false,
        )
        for (source in sources) {
            when (source) {
                AlertOpenSource.CACHED_INTENT -> {
                    val intent = cached?.contentIntent
                    if (intent != null && sendContentIntent(app, intent)) return true
                }
                AlertOpenSource.ACTIVE_NOTIFICATION -> {
                    if (active != null && sendContentIntent(app, active)) return true
                }
                AlertOpenSource.LAUNCHER,
                AlertOpenSource.PHONE_TURN,
                -> return false
            }
        }
        return false
    }

    /** Launches the source app's launcher intent; the last-resort fallback. */
    fun launchPackage(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    private fun cachedTarget(conversationKey: String?): AlertOpenTarget? =
        conversationKey?.takeIf { it.isNotBlank() }?.let(ContentIntentRegistry::get)

    private fun activeIntent(notificationKey: String?, conversationKey: String?): PendingIntent? =
        InboxActiveNotifications.contentIntent(notificationKey, conversationKey)

    @Suppress("DEPRECATION")
    private fun sendContentIntent(context: Context, pendingIntent: PendingIntent): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
            } else {
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
            }
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(mode)
                .toBundle()
            pendingIntent.send(context, 0, Intent(), null, null, null, options)
        } else {
            pendingIntent.send(context, 0, Intent())
        }
        true
    } catch (e: PendingIntent.CanceledException) {
        // The source app replaced or dismissed the notification; the next
        // source (active notification or launcher) is the fallback.
        false
    } catch (e: Exception) {
        false
    }
}
