package com.idupi.app.data.vehicle.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.idupi.app.MainActivity
import com.idupi.app.R
import com.idupi.app.data.vehicle.IduCarBridgeRole
import com.idupi.app.data.vehicle.VehicleGarageProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Explicit user-controlled `connectedDevice` foreground service hosting
 * [IduCarBridgeServer] while driving with an AI Box / Android car screen.
 *
 * Watches [ConnectivityManager] network/link changes to rebind automatically
 * when transitioning from home Wi-Fi to car Hotspot, reacts live to
 * [IduCarBridgeServer.status] to keep the notification accurate, and handles
 * Android 15+ `onTimeout` cleanly.
 */
class IduCarBridgeService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var statusObserverJob: Job? = null
    private var networkRetryJob: Job? = null
    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var hasEverStartedServer = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdownCleanly()
            return START_NOT_STICKY
        }

        ensureChannel()
        if (!startForegroundSafe(buildNotification("Iniciando puente local IDUCar…"))) {
            stopSelf()
            return START_NOT_STICKY
        }

        registerNetworkObserver()
        observeServerStatus()

        serviceScope.launch {
            val repo = VehicleGarageProvider.get(applicationContext)
            val cfg = repo.ensureLoaded().iduCarConfig
            if (cfg.bridgeRole != IduCarBridgeRole.PHONE_HOST) {
                shutdownCleanly()
                return@launch
            }
            val port = cfg.bridgePort.takeIf { IduCarBridgeProtocol.isValidPort(it) }
                ?: IduCarBridgeProtocol.DEFAULT_PORT
            val started = IduCarBridgeServer.start(
                context = applicationContext,
                port = port,
                pin = cfg.bridgePin,
                token = cfg.bridgeToken,
            )
            if (started) {
                hasEverStartedServer = true
            } else {
                shutdownCleanly()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground service timeout reached (type=$fgsType); stopping bridge cleanly")
        shutdownCleanly()
    }

    override fun onDestroy() {
        unregisterNetworkObserver()
        statusObserverJob?.cancel()
        networkRetryJob?.cancel()
        IduCarBridgeServer.stop()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun shutdownCleanly() {
        unregisterNetworkObserver()
        networkRetryJob?.cancel()
        IduCarBridgeServer.stop()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun startForegroundSafe(notification: Notification): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    } catch (error: Exception) {
        Log.w(TAG, "cannot promote bridge service to foreground: ${error.javaClass.simpleName}")
        false
    }

    private fun observeServerStatus() {
        if (statusObserverJob?.isActive == true) return
        statusObserverJob = serviceScope.launch {
            IduCarBridgeServer.status.collect { st ->
                when {
                    st.running -> {
                        networkRetryJob?.cancel()
                        networkRetryJob = null
                        val endpoint = st.boundIp?.let { "$it:${st.port}" } ?: "puerto ${st.port}"
                        val iface = st.boundInterface?.let { " ($it)" }.orEmpty()
                        val label = if (st.paired) "Emparejado · $endpoint$iface" else "Listo para emparejar · $endpoint$iface"
                        updateNotification(label)
                    }
                    st.waitingForNetwork -> {
                        updateNotification("Esperando Hotspot o Wi-Fi local…")
                        ensureWaitingNetworkRetryLoop()
                    }
                    hasEverStartedServer -> {
                        // Only explicit stop or fatal stop reaches running=false && waitingForNetwork=false.
                        shutdownCleanly()
                    }
                }
            }
        }
    }

    /**
     * Downstream mobile Hotspot interfaces (`swlan0` / `ap0`) do not always trigger
     * upstream [ConnectivityManager.NetworkCallback] events; poll every 3s ONLY
     * while waiting for a local interface to appear.
     */
    private fun ensureWaitingNetworkRetryLoop() {
        if (networkRetryJob?.isActive == true) return
        networkRetryJob = serviceScope.launch {
            while (isActive && IduCarBridgeServer.status.value.waitingForNetwork) {
                delay(3_000L)
                IduCarBridgeServer.rebindIfNetworkChanged(applicationContext)
            }
        }
    }

    private fun updateNotification(text: String) {
        runCatching {
            getSystemService(NotificationManager::class.java)
                ?.notify(NOTIFICATION_ID, buildNotification(text))
        }
    }

    private fun registerNetworkObserver() {
        if (networkCallback != null) return
        val cm = runCatching {
            getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = triggerRebind()
            override fun onLost(network: Network) = triggerRebind()
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) = triggerRebind()
        }
        val registered = runCatching {
            cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb)
            true
        }.getOrDefault(false)
        if (registered) {
            connectivityManager = cm
            networkCallback = cb
        }
    }

    private fun unregisterNetworkObserver() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        connectivityManager = null
    }

    private fun triggerRebind() {
        serviceScope.launch {
            IduCarBridgeServer.rebindIfNetworkChanged(applicationContext)
        }
    }

    private fun ensureChannel() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Puente local IDUCar",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Mantiene activo el enlace local entre tu teléfono y la pantalla del auto."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, IduCarBridgeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.idupi_mark)
            .setContentTitle("Puente IDUCar activo")
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, "Detener", stopIntent)
            .build()
    }

    companion object {
        private const val TAG = "IduCarBridgeService"
        private const val CHANNEL_ID = "iducar_local_bridge"
        private const val NOTIFICATION_ID = 4210
        const val ACTION_START = "com.idupi.app.iducar.bridge.START"
        const val ACTION_STOP = "com.idupi.app.iducar.bridge.STOP"

        fun start(context: Context): Boolean = runCatching {
            val intent = Intent(context.applicationContext, IduCarBridgeService::class.java)
                .setAction(ACTION_START)
            ContextCompat.startForegroundService(context.applicationContext, intent)
            true
        }.onFailure { error ->
            Log.w(TAG, "startForegroundService rejected: ${error.javaClass.simpleName}")
        }.getOrDefault(false)

        fun stop(context: Context) {
            IduCarBridgeServer.stop()
            runCatching {
                context.applicationContext.stopService(
                    Intent(context.applicationContext, IduCarBridgeService::class.java)
                )
            }
        }
    }
}
