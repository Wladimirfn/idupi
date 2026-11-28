package com.idupi.app.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.health.scale.HealthWeightWriter
import com.idupi.app.data.health.scale.MiBeaconCrypto
import com.idupi.app.data.health.scale.MiBeaconFrame
import com.idupi.app.data.health.scale.ScaleFrameLog
import com.idupi.app.data.health.scale.ScaleFrameRecord
import com.idupi.app.data.health.scale.ScalePermissions
import com.idupi.app.data.health.scale.XiaomiScaleScanner
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One S200 measurement, already confirmed by the owner in the UI. */
data class ScaleMeasurement(
    val profile: Int,
    val weightKg: Double,
    val timestampSeconds: Long,
    val counter: Int,
)

/** State of the "Pesa Xiaomi S200" card (polish round T6). */
data class XiaomiScaleState(
    val isScanning: Boolean = false,
    val secondsLeft: Int = 0,
    /** Newest 200 MiBeacon frames, already redacted. */
    val frames: List<ScaleFrameRecord> = emptyList(),
    val s200Frames: Int = 0,
    val encryptedFrames: Int = 0,
    val objectFrames: Int = 0,
    val idleFrames: Int = 0,
    val hasBindkey: Boolean = false,
    val bindkeyMessage: String? = null,
    val measurement: ScaleMeasurement? = null,
    val message: String? = null,
    val isSaving: Boolean = false,
    val healthConnectAvailable: Boolean = true,
)

/**
 * Passive S200 flow (polish round T6): listens for MiBeacon FE95 frames for
 * 60 s, keeps a redacted capture for the diagnostic sheet, decrypts 0x4E16
 * with the optional bindkey, and writes a WeightRecord only after the owner
 * confirms the reading against the scale display.
 *
 * `IdupiScale` logs carry counts and product ids only; the MAC and the key
 * never reach a log line.
 */
class XiaomiScaleViewModel(application: Application) : AndroidViewModel(application) {

    private val frameLog = ScaleFrameLog()
    private val keyStore = XiaomiBleKeyStore(application)
    private val weightWriter = HealthWeightWriter(application)

    @Volatile
    private var bindkey: ByteArray? = null

    private var countdown: Job? = null

    private val _state = MutableStateFlow(
        XiaomiScaleState(healthConnectAvailable = weightWriter.isAvailable())
    )
    val state: StateFlow<XiaomiScaleState> = _state.asStateFlow()

    private val scanner = XiaomiScaleScanner(
        context = application,
        onFrame = ::onFrame,
        onStopped = ::onScanStopped,
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = keyStore.loadAll().defaultKey
            bindkey = loaded
            _state.update { it.copy(hasBindkey = loaded != null) }
        }
    }

    /** Starts the 60 s low-latency scan after the permission gate passed. */
    fun startScan() {
        if (_state.value.isScanning) return
        val context = getApplication<Application>()
        if (!ScalePermissions.granted(context)) {
            _state.update { it.copy(message = ScalePermissions.deniedMessage()) }
            return
        }
        frameLog.clear()
        _state.update {
            it.copy(
                secondsLeft = 0,
                frames = emptyList(),
                s200Frames = 0,
                encryptedFrames = 0,
                objectFrames = 0,
                idleFrames = 0,
                measurement = null,
                message = null,
            )
        }
        if (!scanner.start()) return
        _state.update {
            it.copy(
                isScanning = true,
                secondsLeft = (XiaomiScaleScanner.DURATION_MS / 1000).toInt(),
            )
        }
        startCountdown()
    }

    fun stopScan() {
        scanner.stop()
    }

    fun onBluetoothPermissionDenied() {
        _state.update { it.copy(message = ScalePermissions.deniedMessage()) }
    }

    fun saveBindkey(raw: String) {
        val parsed = MiBeaconCrypto.parseBindkey(raw)
        if (parsed == null) {
            _state.update {
                it.copy(bindkeyMessage = "El bindkey debe tener 32 caracteres hexadecimales.")
            }
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { keyStore.saveForMac(null, parsed) }
            if (saved) {
                bindkey = parsed
                _state.update {
                    it.copy(
                        hasBindkey = true,
                        bindkeyMessage = "Bindkey guardado en este teléfono.",
                    )
                }
            } else {
                _state.update { it.copy(bindkeyMessage = "No se pudo guardar el bindkey.") }
            }
        }
    }

    fun clearBindkey() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { keyStore.clearDefault() }
            bindkey = null
            _state.update {
                it.copy(hasBindkey = false, bindkeyMessage = "Bindkey eliminado.")
            }
        }
    }

    /** "No coincide": the owner compared against the display and rejected it. */
    fun discardMeasurement() {
        _state.update {
            it.copy(
                measurement = null,
                message = "No coincide. Vuelve a pesarte cuando quieras.",
            )
        }
    }

    fun onWeightPermissionDenied() {
        _state.update {
            it.copy(message = "Sin permiso de escritura, IDUPI no puede guardar el peso en Salud.")
        }
    }

    /** Writes the confirmed reading; the UI asks Health Connect first. */
    fun saveMeasurement() {
        val measurement = _state.value.measurement ?: return
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true, message = null) }
        viewModelScope.launch {
            val clientRecordId = MiBeaconCrypto.clientRecordId(
                counter = measurement.counter,
                timestampSeconds = measurement.timestampSeconds,
            )
            val saved = weightWriter.write(
                weightKg = measurement.weightKg,
                timestampSeconds = measurement.timestampSeconds,
                clientRecordId = clientRecordId,
            )
            _state.update {
                it.copy(
                    isSaving = false,
                    measurement = if (saved) null else it.measurement,
                    message = if (saved) {
                        "Peso guardado en Salud."
                    } else {
                        "No se pudo guardar en Salud. Revisa el permiso de Health Connect."
                    },
                )
            }
        }
    }

    private fun onFrame(frame: MiBeaconFrame, raw: ByteArray, address: ByteArray?) {
        val record = ScaleFrameRecord(
            productId = frame.productId,
            frameControl = frame.frameControl,
            counter = frame.counter,
            length = frame.rawLength,
            encrypted = frame.encrypted,
            objectId = frame.objectId,
            macSuffix = frame.macSuffix,
            rawHex = frame.rawHex,
            isS200 = frame.isS200,
            capturedAtMillis = System.currentTimeMillis(),
        )
        frameLog.add(record)
        val state = _state.updateAndGet { current ->
            current.copy(
                frames = frameLog.snapshot(),
                s200Frames = current.s200Frames + if (frame.isS200) 1 else 0,
                encryptedFrames = current.encryptedFrames + if (frame.encrypted) 1 else 0,
                objectFrames = current.objectFrames + if (frame.hasObject) 1 else 0,
                idleFrames = current.idleFrames + if (!frame.hasObject) 1 else 0,
            )
        }
        Log.i(TAG, "frame product=0x%04X s200=${frame.isS200}".format(frame.productId))

        if (!frame.isS200 || !frame.hasObject || state.measurement != null) return
        val reading = MiBeaconCrypto.read(raw, address, bindkey)
        if (reading != null) {
            _state.update {
                it.copy(
                    measurement = ScaleMeasurement(
                        profile = reading.profile,
                        weightKg = reading.weightKg,
                        timestampSeconds = reading.timestampSeconds,
                        counter = frame.counter,
                    )
                )
            }
            scanner.stop()
            return
        }
        val message = when {
            frame.encrypted && bindkey == null -> ENCRYPTED_MESSAGE
            frame.encrypted -> "No se pudo descifrar el anuncio. Revisa el bindkey."
            else -> null
        }
        if (message != null) {
            _state.update { if (it.message == message) it else it.copy(message = message) }
        }
    }

    private fun onScanStopped(reason: String?) {
        countdown?.cancel()
        countdown = null
        val current = _state.value
        val message = when {
            reason != null -> reason
            current.measurement != null -> current.message
            current.s200Frames == 0 -> {
                "No se detectó la pesa S200. Acércala al teléfono y vuelve a intentar."
            }
            current.objectFrames == 0 && current.encryptedFrames > 0 -> ENCRYPTED_MESSAGE
            current.objectFrames == 0 -> GATT_MESSAGE
            else -> "No se pudo leer el peso. Vuelve a pesarte."
        }
        Log.i(
            TAG,
            "scan stopped frames=${current.frames.size} s200=${current.s200Frames} " +
                "objects=${current.objectFrames} encrypted=${current.encryptedFrames}",
        )
        _state.update {
            it.copy(
                isScanning = false,
                secondsLeft = 0,
                message = message ?: it.message,
            )
        }
    }

    private fun startCountdown() {
        countdown?.cancel()
        countdown = viewModelScope.launch {
            var seconds = XiaomiScaleScanner.DURATION_MS / 1000
            while (seconds > 0) {
                delay(1_000)
                seconds -= 1
                _state.update { it.copy(secondsLeft = seconds.toInt()) }
            }
        }
    }

    override fun onCleared() {
        countdown?.cancel()
        scanner.stop()
        super.onCleared()
    }

    private companion object {
        const val TAG = "IdupiScale"

        const val ENCRYPTED_MESSAGE =
            "La pesa envía el peso cifrado. Pega el bindkey de 32 caracteres para leerlo."

        const val GATT_MESSAGE =
            "La pesa solo envió anuncios inactivos. Puede que esta revisión necesite la " +
                "ruta GATT, que IDUPI todavía no implementa."
    }
}
