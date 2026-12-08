package com.idupi.app.data.phone.control

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.idupi.app.data.phone.shell.ShellBridgeRecovery
import com.idupi.app.data.startup.StartupServiceRestarter
import kotlinx.coroutines.CancellationException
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
 *
 * R9d: an update also leaves the owner's opt-in services off (only the
 * notification listener survives a KingInstaller reinstall). The restart pass
 * runs first, inside the broadcast window, because MY_PACKAGE_REPLACED is a
 * foreground-service start exemption on Android 14+. It brings back the local
 * car bridge and requests the accessibility rebind the owner enabled.
 */
class PackageReplacedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val appContext = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                StartupServiceRestarter.restartEnabled(appContext, trigger = "update")
                delay(GRACE_MS)
                runCatching { AccessibilityKick.maybeKick(appContext) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "update recovery failed: ${error.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
            // An app update leaves the old helper's instrumentation running,
            // so a newer embedded helper would never be installed. The
            // recovery reinstalls it and restarts the bridge; it outlives the
            // broadcast window on purpose (the notification listener keeps the
            // process alive) and is single-flight with the other triggers.
            runCatching {
                ShellBridgeRecovery.recover(appContext, trigger = "update")
            }
        }
    }

    private companion object {
        const val TAG = "IdupiPhoneShell"
        const val GRACE_MS = 5_000L
    }
}
