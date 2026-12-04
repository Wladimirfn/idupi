package com.idupi.app.data.phone.shell

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.idupi.app.data.startup.StartupServiceRestarter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Boot trigger for the shell bridge recovery (phone-shell T6).
 *
 * Android drops Wireless debugging on reboot, so a paired phone needs adbd
 * turned back on and the helper restarted. The broadcast itself only hands off
 * to [PhoneShellService], which is a foreground service and therefore survives
 * long enough to wait for Wi-Fi and run the bootstrap. BOOT_COMPLETED arrives
 * after the owner unlocks, so the credential-protected pairing/key stores are
 * readable.
 *
 * R9d: the same broadcast also restarts the services the owner enabled (the
 * local car bridge and the accessibility bubble/agent). Only the system sends
 * BOOT_COMPLETED, so the receiver stays unexported.
 */
class BootRecoveryReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        Log.i(TAG, "recovery(boot): scheduling")
        runCatching { PhoneShellService.startBootRecovery(appContext) }
            .onFailure { error ->
                Log.w(TAG, "recovery(boot): could not start the service: ${error.javaClass.simpleName}")
            }

        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                StartupServiceRestarter.restartEnabled(appContext, trigger = "boot")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "recovery(boot): service restart failed: ${error.javaClass.simpleName}")
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val TAG = "IdupiPhoneShell"
    }
}
