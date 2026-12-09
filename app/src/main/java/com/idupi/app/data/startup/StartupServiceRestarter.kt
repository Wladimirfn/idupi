package com.idupi.app.data.startup

import android.content.Context
import android.util.Log
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.phone.control.AccessibilityKick
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import com.idupi.app.data.vehicle.bridge.IduCarBridgeService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Pure decisions for the restart-after-update/boot pass. */
internal object StartupServicePolicy {

    /** The local car bridge only runs when the owner chose Phone Host. */
    fun shouldRestartBridge(role: IduCarBridgeRole): Boolean = role == IduCarBridgeRole.PHONE_HOST

    /** The bubble/agent lives in the accessibility service; rebind it when enabled. */
    fun shouldRebindAccessibility(phoneControlEnabled: Boolean, phoneBubbleEnabled: Boolean): Boolean =
        phoneControlEnabled || phoneBubbleEnabled
}

/**
 * R9d: after a KingInstaller reinstall or a reboot, Android keeps the
 * notification listener bound but leaves the owner's opt-in services off. The
 * alerts briefing and replies then never reach the car, and the bubble never
 * appears.
 *
 * This pass restarts exactly what the owner enabled:
 *  - the local car bridge, when the role is [IduCarBridgeRole.PHONE_HOST],
 *    through the same credential check as the Vehículo screen;
 *  - the accessibility bubble/agent rebind, when phone control or the bubble
 *    is enabled (the service itself is bound by the system grant).
 *
 * BOOT_COMPLETED and MY_PACKAGE_REPLACED are foreground-service start
 * exemptions on Android 14+, so the `connectedDevice` bridge may start from
 * here. Each restarted service writes one content-free log line.
 */
object StartupServiceRestarter {

    private const val TAG = "IdupiStartup"

    suspend fun restartEnabled(context: Context, trigger: String) {
        val appContext = context.applicationContext
        if (EditionFeatures.iduCar) restartBridge(appContext, trigger)
        if (EditionFeatures.phoneControl) rebindAccessibility(appContext, trigger)
    }

    private suspend fun restartBridge(context: Context, trigger: String) {
        val started = withContext(Dispatchers.IO) {
            try {
                val repo = VehicleGarageProvider.get(context)
                val cfg = repo.ensureLoaded().iduCarConfig
                if (!StartupServicePolicy.shouldRestartBridge(cfg.bridgeRole)) {
                    Log.i(TAG, "startup($trigger): bridge off role=${cfg.bridgeRole.name.lowercase()}")
                    return@withContext null
                }
                if (!IduCarBridgeProtocol.isValidPinFormat(cfg.bridgePin) &&
                    !IduCarBridgeProtocol.isValidSessionToken(cfg.bridgeToken)
                ) {
                    repo.rotateBridgePin()
                }
                IduCarBridgeService.start(context)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                Log.w(TAG, "startup($trigger): bridge failed ${error.javaClass.simpleName}")
                null
            }
        }
        if (started != null) {
            Log.i(TAG, "startup($trigger): bridge ${if (started) "started" else "rejected"}")
        }
    }

    private suspend fun rebindAccessibility(context: Context, trigger: String) {
        val control = runCatching { SettingsProvider.repository.phoneControlEnabled.first() }
            .getOrDefault(false)
        val bubble = runCatching { SettingsProvider.repository.phoneBubbleEnabled.first() }
            .getOrDefault(false)
        if (!StartupServicePolicy.shouldRebindAccessibility(control, bubble)) {
            Log.i(TAG, "startup($trigger): accessibility off")
            return
        }
        AccessibilityKick.request(context)
        Log.i(TAG, "startup($trigger): accessibility kick requested")
    }
}
