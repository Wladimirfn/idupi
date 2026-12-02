package com.idupi.app.data.car

import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.car.app.connection.CarConnection
import androidx.lifecycle.Observer
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Detected Android Auto / Automotive connection type. */
enum class CarConnectionKind {
    NOT_CONNECTED,
    PROJECTION,
    NATIVE,
}

/**
 * Process-wide observer for Android Auto projection (wired USB or wireless)
 * and Android Automotive OS connections.
 *
 * Uses Jetpack's official [CarConnection] API with a [UiModeManager] fallback
 * so IDUPI automatically activates car-safe voice alert cards when plugged
 * into a vehicle head unit and cleans them up as soon as the phone unplugs.
 */
object CarConnectionMonitor {

    private const val TAG = "IdupiCarConnection"

    private val _connectionKind = MutableStateFlow(CarConnectionKind.NOT_CONNECTED)
    val connectionKind: StateFlow<CarConnectionKind> = _connectionKind.asStateFlow()

    private val _isCarConnected = MutableStateFlow(false)
    val isCarConnected: StateFlow<Boolean> = _isCarConnected.asStateFlow()

    private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()

    @Volatile
    private var started = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun start(context: Context, onConnectionChanged: ((Boolean) -> Unit)? = null) {
        if (onConnectionChanged != null) {
            listeners.addIfAbsent(onConnectionChanged)
        }
        if (started) return
        synchronized(this) {
            if (started) return
            started = true
        }

        val appContext = context.applicationContext
        // Immediate check via UiModeManager before CarConnection LiveData delivers.
        val initialInCar = runCatching {
            val uiMode = appContext.getSystemService(UiModeManager::class.java)
            uiMode?.currentModeType == Configuration.UI_MODE_TYPE_CAR
        }.getOrDefault(false)
        if (initialInCar) {
            applyConnectionKind(CarConnectionKind.PROJECTION)
        }

        mainHandler.post {
            runCatching {
                val carConnection = CarConnection(appContext)
                val observer = Observer<Int> { rawType ->
                    val kind = when (rawType) {
                        CarConnection.CONNECTION_TYPE_PROJECTION -> CarConnectionKind.PROJECTION
                        CarConnection.CONNECTION_TYPE_NATIVE -> CarConnectionKind.NATIVE
                        else -> CarConnectionKind.NOT_CONNECTED
                    }
                    applyConnectionKind(kind)
                }
                carConnection.type.observeForever(observer)
                Log.i(TAG, "CarConnection monitor active")
            }.onFailure { error ->
                Log.w(TAG, "CarConnection monitor unavailable: ${error.javaClass.simpleName}")
            }
        }
    }

    fun statusLabel(kind: CarConnectionKind = connectionKind.value): String = when (kind) {
        CarConnectionKind.PROJECTION -> "Conectado a Android Auto (proyección)"
        CarConnectionKind.NATIVE -> "Conectado a Android Automotive"
        CarConnectionKind.NOT_CONNECTED -> "Sin conexión al auto"
    }

    internal fun applyConnectionKind(kind: CarConnectionKind) {
        val prevConnected = _isCarConnected.value
        val nextConnected = kind != CarConnectionKind.NOT_CONNECTED
        _connectionKind.value = kind
        _isCarConnected.value = nextConnected
        if (prevConnected != nextConnected) {
            Log.i(TAG, "car connection changed: kind=$kind")
            listeners.forEach { callback ->
                runCatching { callback(nextConnected) }
            }
        }
    }
}
