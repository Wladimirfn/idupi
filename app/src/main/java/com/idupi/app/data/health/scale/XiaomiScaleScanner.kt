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
 * One low-latency scan for every supported Xiaomi scale advertisement (T3):
 * the plaintext Mi Smart Scale (0x181D) and Body Composition (0x181B)
 * services and the MiBeacon FE95 frames (S200, S400/S400 Pro, S800).
 *
 * It never connects: it asks the stack for low-latency BLE scans for
 * [DURATION_MS] and reports each matching service data record. The address is
 * passed along for key selection; it is never logged and never shown whole.
 */
class XiaomiScaleScanner(
    private val context: Context,
    private val onMiFrame: (
        frame: MiBeaconFrame,
        raw: ByteArray,
        address: ByteArray?,
        addressHex: String?,
    ) -> Unit,
    private val onPlainFrame: (
        serviceUuid: String,
        data: ByteArray,
        addressHex: String?,
    ) -> Unit,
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
            val address = result.device?.address
            val addressBytes = addressBytes(address)
            SERVICE_UUIDS.forEach { uuid ->
                val data = runCatching { record.getServiceData(uuid) }.getOrNull()
                    ?: return@forEach
                if (uuid == MIBEACON_UUID) {
                    val frame = MiBeacon.parse(data, addressBytes) ?: return@forEach
                    onMiFrame(frame, data, addressBytes, address)
                } else {
                    onPlainFrame(uuid.uuid.toString(), data, address)
                }
            }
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
        val SERVICE_UUIDS: List<ParcelUuid> = listOf(
            ParcelUuid.fromString(XiaomiScaleModels.SERVICE_MI_SCALE),
            ParcelUuid.fromString(XiaomiScaleModels.SERVICE_BODY_COMPOSITION),
            ParcelUuid.fromString(MiBeacon.SERVICE_UUID),
        )
        private val MIBEACON_UUID = ParcelUuid.fromString(MiBeacon.SERVICE_UUID)
    }
}
