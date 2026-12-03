package com.idupi.app.data.vehicle.obd

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.idupi.app.IduPiApp
import com.idupi.app.data.vehicle.IduCarConfig
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource
import com.idupi.app.data.vehicle.VehicleGarageProvider
import com.idupi.app.data.vehicle.VehicleGarageRepository
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Process-wide OBD2 session owner (A2). It connects only while an IDUCar
 * surface is visible (phone activity or projection), the owner enabled OBD in
 * the phone config, and a bonded device is chosen. Never a background service.
 *
 * Polling is demand-driven by [IduCarSignalBus.wanted]; at most three
 * consecutive query failures are swallowed with a resync before the link is
 * declared lost, and every retry follows [ObdRetryPolicy].
 */
class ObdRepository internal constructor(
    context: Context,
    private val garage: VehicleGarageRepository,
    private val linkFactory: ObdLinkFactory,
) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ObdState>(ObdState.Off)
    val state: StateFlow<ObdState> = _state.asStateFlow()

    private val buses = CopyOnWriteArrayList<IduCarSignalBus>()
    private val activeOwners = mutableSetOf<String>()
    private val linkMutex = Mutex()

    private var loopJob: Job? = null

    @Volatile
    private var activeLink: ObdLink? = null

    @Volatile
    private var receiverRegistered = false

    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            if (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1) !=
                BluetoothAdapter.STATE_ON
            ) {
                return
            }
            scope.launch {
                delay(BLUETOOTH_SETTLE_MS)
                reevaluate(restartConnection = true)
            }
        }
    }

    init {
        scope.launch {
            var last: Pair<Boolean, String?>? = null
            garage.state.collect { stored ->
                val config = stored.iduCarConfig
                val key = config.obdEnabled to config.obdDeviceAddress
                if (key != last) {
                    last = key
                    reevaluate(restartConnection = true)
                }
            }
        }
    }

    /** The host attaches its bus at start; several surfaces may be alive. */
    fun attachBus(bus: IduCarSignalBus) {
        if (!buses.contains(bus)) {
            buses += bus
            reevaluate(restartConnection = false)
        }
    }

    fun detachBus(bus: IduCarSignalBus) {
        if (buses.remove(bus)) {
            bus.clear(IduCarSignalSource.OBD)
        }
    }

    /** Mark a visible surface (phone/projection) active or paused. */
    fun setActive(owner: String, active: Boolean) {
        val changed = synchronized(activeOwners) {
            if (active) activeOwners.add(owner) else activeOwners.remove(owner)
        }
        if (changed) reevaluate(restartConnection = false)
    }

    private fun shouldRun(config: IduCarConfig): Boolean {
        val anyOwner = synchronized(activeOwners) { activeOwners.isNotEmpty() }
        return anyOwner && config.obdEnabled && !config.obdDeviceAddress.isNullOrBlank()
    }

    private fun shouldRunFor(address: String): Boolean {
        val config = garage.state.value.iduCarConfig
        val anyOwner = synchronized(activeOwners) { activeOwners.isNotEmpty() }
        return anyOwner &&
            config.obdEnabled &&
            config.obdDeviceAddress == address
    }

    private fun reevaluate(restartConnection: Boolean) {
        if (!shouldRun(garage.state.value.iduCarConfig)) {
            stopLoop()
            return
        }
        if (restartConnection) stopLoop()
        if (loopJob?.isActive != true) {
            registerBluetoothReceiver()
            loopJob = scope.launch { runLoop() }
        }
    }

    private fun stopLoop() {
        loopJob?.cancel()
        loopJob = null
        runCatching { activeLink?.close() }
        activeLink = null
        buses.forEach { it.clear(IduCarSignalSource.OBD) }
        _state.value = ObdState.Off
        unregisterBluetoothReceiver()
    }

    private suspend fun runLoop() {
        var attempt = 0
        while (kotlin.coroutines.coroutineContext.isActive) {
            val config = garage.state.value.iduCarConfig
            val address = config.obdDeviceAddress
            if (!shouldRun(config) || address == null) break

            _state.value = ObdState.Connecting
            val end = connectAndPoll(address)
            val error = end.error
            if (error == null) break

            _state.value = ObdState.Error(error)
            if (end.wasConnected) attempt = 0
            val delayMs = ObdRetryPolicy.retryDelayMs(error, attempt + 1) ?: break
            attempt++
            delay(delayMs)
        }
    }

    private data class ConnectionEnd(
        val error: ObdErrorKind?,
        val wasConnected: Boolean,
    )

    private suspend fun connectAndPoll(address: String): ConnectionEnd {
        preflight(address)?.let { return ConnectionEnd(it, wasConnected = false) }

        val link = runCatching { linkFactory.create(address) }.getOrElse { error ->
            Log.w(TAG, "could not create OBD link", error)
            return ConnectionEnd(ObdErrorKind.ADAPTER_UNREACHABLE, wasConnected = false)
        }
        activeLink = link

        try {
            linkMutex.withLock {
                link.open()
                val session = Elm327Session(link)

                when (val init = session.initialize()) {
                    is Elm327Session.InitResult.Failed ->
                        return ConnectionEnd(init.kind, wasConnected = false)

                    is Elm327Session.InitResult.Ready -> {
                        val supported = session.supportedPids()
                        if (supported.isEmpty()) {
                            return ConnectionEnd(ObdErrorKind.CAR_SILENT, wasConnected = false)
                        }

                        _state.value = ObdState.On(init.adapterVersion, init.protocol)
                        val engine = ObdPollingEngine(
                            buses = { buses.toList() },
                            session = session,
                            link = link,
                        )
                        while (kotlin.coroutines.coroutineContext.isActive &&
                            shouldRunFor(address)
                        ) {
                            val outcome = engine.pollOnce(
                                supported = supported,
                                voltagePidSupported = ObdPids.MODULE_VOLTAGE in supported,
                            )
                            if (outcome is ObdPollingEngine.Outcome.Lost) {
                                engine.disconnect()
                                return ConnectionEnd(ObdErrorKind.CONNECTION_LOST, true)
                            }
                        }
                        engine.disconnect()
                        return ConnectionEnd(error = null, wasConnected = true)
                    }
                }
            }
        } catch (permission: SecurityException) {
            Log.w(TAG, "OBD permission lost", permission)
            return ConnectionEnd(ObdErrorKind.NO_PERMISSION, wasConnected = false)
        } catch (error: Exception) {
            Log.w(TAG, "OBD link failed", error)
            return ConnectionEnd(ObdErrorKind.ADAPTER_UNREACHABLE, wasConnected = false)
        } finally {
            runCatching { link.close() }
            activeLink = null
        }
    }

    private fun preflight(address: String): ObdErrorKind? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.BLUETOOTH_CONNECT,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            return ObdErrorKind.NO_PERMISSION
        }

        val manager = appContext.getSystemService(BluetoothManager::class.java)
            ?: return ObdErrorKind.BLUETOOTH_OFF
        val adapter = manager.adapter ?: return ObdErrorKind.BLUETOOTH_OFF
        if (!adapter.isEnabled) return ObdErrorKind.BLUETOOTH_OFF

        val device = runCatching { adapter.getRemoteDevice(address) }.getOrNull()
            ?: return ObdErrorKind.NOT_PAIRED
        val bonded = runCatching {
            adapter.bondedDevices.any { it.address.equals(address, ignoreCase = true) }
        }.getOrDefault(false)
        if (!bonded) return ObdErrorKind.NOT_PAIRED

        runCatching { adapter.cancelDiscovery() }
        return null
    }

    private fun registerBluetoothReceiver() {
        if (receiverRegistered) return
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                bluetoothReceiver,
                IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }.onFailure { Log.w(TAG, "could not register the Bluetooth receiver", it) }
    }

    private fun unregisterBluetoothReceiver() {
        if (!receiverRegistered) return
        runCatching { appContext.unregisterReceiver(bluetoothReceiver) }
        receiverRegistered = false
    }

    companion object {
        const val OWNER_PHONE = "phone"
        const val OWNER_PROJECTION = "projection"
        private const val TAG = "ObdRepository"
        private const val BLUETOOTH_SETTLE_MS = 2_000L
    }
}

/** Process singleton, mirroring the other providers in the app. */
object ObdRepositoryProvider {

    @Volatile
    private var instance: ObdRepository? = null

    fun get(context: Context = IduPiApp.instance): ObdRepository =
        instance ?: synchronized(this) {
            instance ?: ObdRepository(
                context = context.applicationContext,
                garage = VehicleGarageProvider.get(context.applicationContext),
                linkFactory = BluetoothObdLinkFactory(context.applicationContext),
            ).also { instance = it }
        }
}
