package com.idupi.app.data.inbox

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * One-tap "open the original notification" path (alert actions T2).
 *
 * Sends the captured content intent first; when it is missing or already
 * canceled, launches the app's launcher intent for the alert's package. The
 * Android 14+ background-activity-start opt-in is attached to the PendingIntent
 * send, so the accessibility-service path is allowed when the platform permits
 * it and the foreground Alertas button always is.
 */
object AlertOpener {

    fun open(context: Context, conversationKey: String?, packageName: String?): Boolean {
        val app = context.applicationContext
        val cached = conversationKey?.takeIf { it.isNotBlank() }
            ?.let(ContentIntentRegistry::get)
        cached?.contentIntent?.let { contentIntent ->
            if (sendContentIntent(app, contentIntent)) return true
        }
        val packageToOpen = packageName?.takeIf { it.isNotBlank() }
            ?: cached?.packageName?.takeIf { it.isNotBlank() }
        return launchApp(app, packageToOpen)
    }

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
        // The source app replaced or dismissed the notification; the launcher
        // fallback is the only path left.
        false
    } catch (e: Exception) {
        false
    }

    private fun launchApp(context: Context, packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
