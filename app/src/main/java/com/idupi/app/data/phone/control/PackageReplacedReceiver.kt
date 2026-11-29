package com.idupi.app.data.phone.control

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.idupi.app.data.phone.shell.ShellBridgeRecovery
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * After IDUPI is updated, the system may keep the accessibility grant recorded
 * while never rebinding the service (phone-shell T7b). This unexported receiver
 * waits the same grace as app start and runs the kick, then lets the shell
 * bridge recovery replace an outdated helper.
 */
class PackageReplacedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                delay(GRACE_MS)
                runCatching { AccessibilityKick.maybeKick(context.applicationContext) }
            } finally {
                pending.finish()
            }
            // An app update leaves the old helper's instrumentation running,
            // so a newer embedded helper would never be installed. The
            // recovery reinstalls it and restarts the bridge; it outlives the
            // broadcast window on purpose (the notification listener keeps the
            // process alive) and is single-flight with the other triggers.
            runCatching {
                ShellBridgeRecovery.recover(context.applicationContext, trigger = "update")
            }
        }
    }

    private companion object {
        const val GRACE_MS = 5_000L
    }
}
