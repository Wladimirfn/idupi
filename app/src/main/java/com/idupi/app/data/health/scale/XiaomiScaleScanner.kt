package com.idupi.app.data.health.scale

import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.util.Log

/**
 * Passive MiBeacon listener for the S200 (polish round T6).
 *
 * It never connects: it asks the stack for low-latency BLE scans for [DURATION_MS]
 * and keeps only results whose service data is under UUID 0xFE95. The MAC is
 * passed to the parser as bytes and is never logged.
 */
class XiaomiScaleScanner(
    private val context: Context,
    private val onFrame: (frame: MiBeaconFrame, raw: ByteArray, address: ByteArray?) -> Unit,
    private val onStopped: (reason: String?) -> Unit,
) {

    private val handler = Handler(Looper.getMainLooper())
    private val timeout = Runnable { stop() }
    private var running = false
    private var scanFailed: String? = null

    private val callback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            if (!running) return
            val record = result.scanRecord ?: return
            val serviceData = record.getServiceData(SERVICE_UUID) ?: return
            val address = addressBytes(result.device?.address)
            val frame = MiBeacon.parse(serviceData, address) ?: return
            onFrame(frame, serviceData, address)
        }

        override fun onScanFailed(errorCode: Int) {
            scanFailed = "El escaneo Bluetooth falló (código $errorCode)."
            stop()
        }
    }

    /** Starts a scan; false when Bluetooth is off or unavailable. */
    fun start(durationMillis: Long = DURATION_MS): Boolean {
        if (running) return true
        scanFailed = null
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onStopped("Activa Bluetooth para escuchar la pesa.")
            return false
        }
        val scanner = runCatching { adapter.bluetoothLeScanner }.getOrNull()
        if (scanner == null) {
            onStopped("Este teléfono no puede escanear Bluetooth LE.")
            return false
        }
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()
        val started = runCatching {
            scanner.startScan(null, settings, callback)
            true
        }.getOrDefault(false)
        if (!started) {
            onStopped("No se pudo iniciar el escaneo Bluetooth.")
            return false
        }
        running = true
        handler.postDelayed(timeout, durationMillis)
        Log.i(TAG, "scan start durationMs=$durationMillis")
        return true
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(timeout)
        val adapter = (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)
            ?.adapter
        runCatching { adapter?.bluetoothLeScanner?.stopScan(callback) }
        Log.i(TAG, "scan stop")
        onStopped(scanFailed)
    }

    private fun addressBytes(address: String?): ByteArray? {
        if (address.isNullOrBlank()) return null
        val parts = address.split(':')
        if (parts.size != 6) return null
        return runCatching {
            ByteArray(6) { index -> parts[index].toInt(16).toByte() }
        }.getOrNull()
    }

    companion object {
        private const val TAG = "IdupiScale"
        const val DURATION_MS = 60_000L
        val SERVICE_UUID: ParcelUuid = ParcelUuid.fromString(MiBeacon.SERVICE_UUID)
    }
}
