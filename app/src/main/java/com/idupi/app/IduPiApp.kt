package com.idupi.app

import android.app.Application
import android.util.Log
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.data.car.CarConnectionMonitor
import com.idupi.app.data.car.CarMessagingBridge
import com.idupi.app.data.connection.ConnectionStorage
import com.idupi.app.data.health.nudge.HealthNudgeScheduler
import com.idupi.app.data.inbox.InboxAlertHost
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.notification.DeliveryWatcher
import com.idupi.app.data.notification.IduPiWaterDropSound
import com.idupi.app.data.edition.EditionFeatures
import com.idupi.app.data.phone.control.AccessibilityKick
import com.idupi.app.data.routines.RoutineSuggestionScheduler
import com.idupi.app.data.settings.AppSettingsProvider
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.VehicleGarageProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class IduPiApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var deliveryWatcher: DeliveryWatcher? = null
    @Volatile
    private var carConnectJob: kotlinx.coroutines.Job? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        // P3: shared theme/agent settings. Starting here keeps the cache warm and
        // lets the bubble service read the server default even when MainActivity
        // never ran; the stream reconnects once the saved host is applied.
        AppSettingsProvider.start(appScope)
        appScope.launch {
            val notices = InboxLocalNoticesProvider.notices
            try {
                notices.load()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w("IdupiInbox", "local inbox could not be loaded: ${error.javaClass.simpleName}")
            }
            combine(notices.state, SettingsProvider.repository.inboxSettings) { state, settings ->
                state to settings.silencedConversations
            }.collect { (state, silenced) ->
                if (state != null) InboxAlertHost.showSaved(state, silenced)
            }
        }
        // R10c: start the garage read at process start so the first agent
        // prompt already has the vehicle summary (the repository loads on its
        // own IO scope; this only constructs it early).
        VehicleGarageProvider.get(this)
        // R10d: notification builders need a synchronous answer for the sound
        // twin, so the owner switch is cached and refreshed here.
        appScope.launch {
            SettingsProvider.repository.inboxSettings
                .map { it.waterDropNotificationsEnabled }
                .distinctUntilChanged()
                .collect { IduPiWaterDropSound.setEnabled(it) }
        }
        // phone-shell T7b: after an app start the accessibility service may be
        // enabled in Settings but not bound. The request waits a short grace so
        // the system can bind it first, then the kick only runs if it did not.
        if (EditionFeatures.phoneControl) AccessibilityKick.request(this)

        // Task D1: ensure the hourly health-nudge pass is scheduled while the
        // owner switch stays on (idempotent UPDATE of the unique periodic work).
        HealthNudgeScheduler.attach(this)

        // Task H1: ensure the hourly routine-suggestion pass is scheduled while
        // the owner switch ("Sugerencias de rutina") stays on.
        RoutineSuggestionScheduler.attach(this)

        // Phase 3: observe Android Auto projection so voice assistant & alert
        // cards appear only while connected to the car and clean up on unplug.
        // Without it no car surface of IDUCar ever turns on (Play edition).
        if (EditionFeatures.iduCar) CarConnectionMonitor.start(this) { connected ->
            carConnectJob?.cancel()
            carConnectJob = null
            if (connected) {
                carConnectJob = appScope.launch {
                    val settings = runCatching { SettingsProvider.repository.inboxSettings.first() }.getOrNull()
                    if (CarConnectionMonitor.isCarConnected.value &&
                        settings?.androidAutoAssistantCardEnabled != false
                    ) {
                        CarMessagingBridge.postAssistantCard(
                            context = this@IduPiApp,
                            alertUser = false,
                        )
                    }
                }
            } else {
                com.idupi.app.data.car.CarAlertThrottle.shared.reset()
                CarMessagingBridge.clearCarNotifications(this)
            }
        }
    }

    /**
     * Starts the APK-delivery poller once per process. MainActivity calls this
     * AFTER applying the saved connection profile to the client, so the first
     * poll cannot race the configuration and hit the default host.
     *
     * While no server is configured the watcher idles on its error backoff;
     * it starts polling as soon as a profile exists.
     */
    fun startDeliveryWatcher() {
        if (deliveryWatcher != null) return
        val connectionStorage = ConnectionStorage(this)
        deliveryWatcher = DeliveryWatcher(
            context = this,
            clientSource = IduPiClientProvider,
            isServerConfigured = connectionStorage::hasConfiguredServer
        ).also { it.start(appScope) }
    }

    /**
     * Stops the poller. "Borrar credenciales" calls this so the loop cannot
     * keep hitting the old server with the old token; [startDeliveryWatcher]
     * starts a fresh loop once a profile is saved again.
     */
    fun stopDeliveryWatcher() {
        deliveryWatcher?.stop()
        deliveryWatcher = null
    }

    companion object {
        lateinit var instance: IduPiApp
            private set
    }
}
