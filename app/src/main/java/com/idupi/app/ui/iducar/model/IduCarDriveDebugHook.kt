package com.idupi.app.ui.iducar.model

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.idupi.app.BuildConfig

/**
 * Debug-only override for the R5 driving scene. On a debug build the owner can
 * force the stage into its moving mode without driving, with:
 *
 * ```
 * adb shell am broadcast -a com.idupi.app.debug.IDUCAR_DRIVE --ef speed 60
 * adb shell am broadcast -a com.idupi.app.debug.IDUCAR_DRIVE --ez clear true
 * ```
 *
 * [BuildConfig.DEBUG] is false in release builds, so nothing is ever registered
 * and the override cannot be set there.
 */
internal class IduCarDriveDebugHook(
    private val context: Context,
    private val onSpeed: (Float?) -> Unit,
) {

    private var receiver: BroadcastReceiver? = null

    fun start() {
        if (!BuildConfig.DEBUG) return
        if (receiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != ACTION) return
                if (intent.getBooleanExtra(EXTRA_CLEAR, false)) {
                    onSpeed(null)
                } else {
                    onSpeed(intent.getFloatExtra(EXTRA_SPEED, DEFAULT_SPEED_KMH))
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(ACTION),
                ContextCompat.RECEIVER_EXPORTED,
            )
            this.receiver = receiver
        }
    }

    fun stop() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    companion object {
        /** Broadcast action read only by debug builds. */
        const val ACTION = "com.idupi.app.debug.IDUCAR_DRIVE"

        /** Speed to hold, in km/h. */
        const val EXTRA_SPEED = "speed"

        /** Set to true to drop the override and follow the car again. */
        const val EXTRA_CLEAR = "clear"

        /** Speed used when the broadcast carries no `speed` extra. */
        private const val DEFAULT_SPEED_KMH = 60f
    }
}
