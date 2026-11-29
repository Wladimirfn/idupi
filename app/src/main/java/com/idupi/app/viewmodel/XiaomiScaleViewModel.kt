package com.idupi.app.viewmodel

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.health.scale.HealthWeightWriter
import com.idupi.app.data.health.scale.MiBeacon
import com.idupi.app.data.health.scale.MiBeaconCrypto
import com.idupi.app.data.health.scale.MiBeaconFrame
import com.idupi.app.data.health.scale.PlainScaleParser
import com.idupi.app.data.health.scale.S400Reading
import com.idupi.app.data.health.scale.ScaleDecryptResult
import com.idupi.app.data.health.scale.ScaleFamily
import com.idupi.app.data.health.scale.ScaleFrameLog
import com.idupi.app.data.health.scale.ScaleFramePolicy
import com.idupi.app.data.health.scale.ScaleFrameRecord
import com.idupi.app.data.health.scale.ScaleHealth
import com.idupi.app.data.health.scale.ScalePacketAssembler
import com.idupi.app.data.health.scale.ScalePermissions
import com.idupi.app.data.health.scale.ScaleUnit
import com.idupi.app.data.health.scale.XiaomiScaleIdentity
import com.idupi.app.data.health.scale.XiaomiScaleModels
import com.idupi.app.data.health.scale.XiaomiScaleScanner
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/** One scale measurement, already confirmed by the owner in the UI. */
data class ScaleMeasurement(
    val family: ScaleFamily,
    val weightKg: Double,
    val timestampSeconds: Long,
    /** MiBeacon frame counter; null for the plaintext services. */
    val counter: Int?,
    val profile: Int?,
    val impedanceOhms: Double?,
    val heartRateBpm: Int?,
    /** e.g. `100.0 lb` when the scale reported pounds. */
    val unitNote: String?,
    val macSuffix: String?,
    val recordId: String,
)

/** State of the "Pesa Xiaomi" card (T3). */
data class XiaomiScaleState(
    val isScanning: Boolean = false,
    val secondsLeft: Int = 0,
    /** Newest 200 advertisements, already redacted. */
    val frames: List<ScaleFrameRecord> = emptyList(),
    /** Recognized scale advertisements (plaintext or MiBeacon). */
    val scaleFrames: Int = 0,
    val plainFrames: Int = 0,
    val s200Frames: Int = 0,
    val s400Frames: Int = 0,
    val encryptedFrames: Int = 0,
    val objectFrames: Int = 0,
    val idleFrames: Int = 0,
    val hasBindkey: Boolean = false,
    /** True when the manual/default bindkey exists (the key input hides). */
    val hasDefaultKey: Boolean = false,
    val macKeys: Int = 0,
    val bindkeyMessage: String? = null,
    val detectedModel: String? = null,
    val detectedNote: String? = null,
    val measurement: ScaleMeasurement? = null,
    val message: String? = null,
    val isSaving: Boolean = false,
    val healthConnectAvailable: Boolean = true,
)

/**
 * Generic Xiaomi scale flow (T3): one 60 s scan listens for the plaintext
 * 0x181D/0x181B services and the MiBeacon FE95 frames, identifies the family,
 * picks the key of the frame MAC from the imported per-MAC store, assembles
 * S400 split packets, and stops as soon as a stable reading is confirmed. The
 * owner still confirms before anything is written to Health Connect.
 *
 * `IdupiScale` logs carry counts, product ids and families only: no MAC and no
 * key ever reaches a log line.
 */
class XiaomiScaleViewModel(application: Application) : AndroidViewModel(application) {

    private val frameLog = ScaleFrameLog()
    private val keyStore = XiaomiBleKeyStore(application)
    private val deviceStore = XiaomiDeviceStore(application)
    private val weightWriter = HealthWeightWriter(application)
    private val assembler = ScalePacketAssembler()

    @Volatile
    private var keys: XiaomiBleKeys = XiaomiBleKeys()

    @Volatile
    private var importedBle: List<XiaomiStoredDevice> = emptyList()

    private var starting = false
    private var countdown: Job? = null
    private var s400FlushJob: Job? = null

    @Volatile
    private var pendingS400Key: String? = null

    @Volatile
    private var lastS400Family: ScaleFamily = ScaleFamily.S400

    @Volatile
    private var lastS400Frame: MiBeaconFrame? = null

    private val _state = MutableStateFlow(
        XiaomiScaleState(healthConnectAvailable = weightWriter.isAvailable())
    )
    val state: StateFlow<XiaomiScaleState> = _state.asStateFlow()

    private val scanner = XiaomiScaleScanner(
        context = application,
        onMiFrame = ::onMiFrame,
        onPlainFrame = ::onPlainFrame,
        onStopped = ::onScanStopped,
    )

    init {
        viewModelScope.launch(Dispatchers.IO) {
            applyKeys(keyStore.loadAll())
            importedBle = deviceStore.load().filter { it.did.startsWith("blt.") }
        }
    }

    /** Starts the 60 s low-latency scan after the permission gate passed. */
    fun startScan() {
        if (_state.value.isScanning || starting) return
        val context = getApplication<Application>()
        if (!ScalePermissions.granted(context)) {
            _state.update { it.copy(message = ScalePermissions.deniedMessage()) }
            return
        }
        starting = true
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                keyStore.loadAll() to deviceStore.load().filter { it.did.startsWith("blt.") }
            }
            applyKeys(loaded.first)
            importedBle = loaded.second
            starting = false
            beginScan()
        }
    }

    private fun beginScan() {
        if (_state.value.isScanning) return
        frameLog.clear()
        assembler.reset()
        s400FlushJob?.cancel()
        s400FlushJob = null
        pendingS400Key = null
        lastS400Frame = null
        _state.update {
            it.copy(
                secondsLeft = 0,
                frames = emptyList(),
                scaleFrames = 0,
                plainFrames = 0,
                s200Frames = 0,
                s400Frames = 0,
                encryptedFrames = 0,
                objectFrames = 0,
                idleFrames = 0,
                detectedModel = null,
                detectedNote = null,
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
                applyKeys(withContext(Dispatchers.IO) { keyStore.loadAll() })
                _state.update {
                    it.copy(bindkeyMessage = "Clave guardada en este teléfono.")
                }
            } else {
                _state.update { it.copy(bindkeyMessage = "No se pudo guardar el bindkey.") }
            }
        }
    }

    fun clearBindkey() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { keyStore.clearDefault() }
            applyKeys(withContext(Dispatchers.IO) { keyStore.loadAll() })
            _state.update {
                it.copy(bindkeyMessage = "Clave predeterminada eliminada.")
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

    /** Weight, plus heart rate when the scale measured it and the grant exists. */
    fun requiredHealthPermissions(): Set<String> = buildSet {
        add(ScaleHealth.WEIGHT_WRITE_PERMISSION)
        if (_state.value.measurement?.heartRateBpm != null) {
            add(ScaleHealth.HEART_RATE_WRITE_PERMISSION)
        }
    }

    /** Writes the confirmed reading; the UI asks Health Connect first. */
    fun saveMeasurement() {
        val measurement = _state.value.measurement ?: return
        if (_state.value.isSaving) return
        _state.update { it.copy(isSaving = true, message = null) }
        viewModelScope.launch {
            val savedWeight = weightWriter.write(
                weightKg = measurement.weightKg,
                timestampSeconds = measurement.timestampSeconds,
                clientRecordId = measurement.recordId,
            )
            val savedHeartRate = if (savedWeight && measurement.heartRateBpm != null) {
                weightWriter.writeHeartRate(
                    bpm = measurement.heartRateBpm,
                    timestampSeconds = measurement.timestampSeconds,
                    clientRecordId = "${measurement.recordId}-hr",
                )
            } else {
                null
            }
            val message = when {
                !savedWeight ->
                    "No se pudo guardar en Salud. Revisa el permiso de Health Connect."
                savedHeartRate == true -> "Peso y pulso guardados en Salud."
                savedHeartRate == false ->
                    "Peso guardado. El pulso queda solo en la tarjeta: falta el permiso " +
                        "de pulso en Health Connect."
                measurement.impedanceOhms != null && !ScaleHealth.IMPEDANCE_RECORD_SUPPORTED ->
                    "Peso guardado en Salud. La impedancia queda solo en esta tarjeta."
                else -> "Peso guardado en Salud."
            }
            _state.update {
                it.copy(
                    isSaving = false,
                    measurement = if (savedWeight) null else it.measurement,
                    message = message,
                )
            }
        }
    }

    // --- Frames -------------------------------------------------------------

    private fun onMiFrame(
        frame: MiBeaconFrame,
        raw: ByteArray,
        addressBytes: ByteArray?,
        addressHex: String?,
    ) {
        captureMi(frame)
        val family = XiaomiScaleModels.familyForProduct(frame.productId) ?: return
        setDetected(family)
        if (family == ScaleFamily.S800) {
            setDetected(family, S800_NOTE)
            return
        }
        if (_state.value.measurement != null) return
        if (!frame.hasObject) return
        // S200/S400 readings only exist encrypted; a plaintext 0x4E16/0x6E16
        // object is an injected reading and never becomes a measurement.
        if (!ScaleFramePolicy.accepts(family, frame.encrypted)) {
            setMessage(PLAINTEXT_MESSAGE)
            return
        }

        val header = MiBeacon.header(raw, addressBytes) ?: return
        val decrypted = XiaomiScaleIdentity.decryptFrame(raw, header, keys, frame.macBytes)
        val payload = when (decrypted) {
            ScaleDecryptResult.MissingKey -> {
                reportMissingKey(frame.macBytes)
                return
            }
            ScaleDecryptResult.WrongKey -> {
                reportWrongKey(frame.macBytes)
                return
            }
            ScaleDecryptResult.NotEncrypted -> {
                setMessage(PLAINTEXT_MESSAGE)
                return
            }
            is ScaleDecryptResult.Payload -> decrypted.bytes
        }

        when (family) {
            ScaleFamily.S200 -> deliverS200(frame, payload)
            ScaleFamily.S400, ScaleFamily.S400_PRO ->
                deliverS400(family, frame, addressHex, payload)
            else -> Unit
        }
    }

    private fun onPlainFrame(serviceUuid: String, data: ByteArray, addressHex: String?) {
        val family = XiaomiScaleModels.familyForService(serviceUuid) ?: return
        capturePlain(serviceUuid, data, addressHex)
        setDetected(family)

        val reading = PlainScaleParser.parse(serviceUuid, data) ?: return
        reading.note?.let(::setMessage)
        if (_state.value.measurement != null) return
        if (!reading.isSaveable) return
        val weight = reading.weightKg ?: return

        val now = nowSeconds()
        val suffix = suffixOf(addressHex)
        val unitNote = when (reading.unit) {
            ScaleUnit.LB -> String.format(Locale.US, "%.2f lb", reading.rawWeight / 100.0)
            ScaleUnit.KG, ScaleUnit.JIN -> null
        }
        deliver(
            ScaleMeasurement(
                family = family,
                weightKg = weight,
                timestampSeconds = now,
                counter = null,
                profile = null,
                impedanceOhms = reading.impedanceOhms,
                heartRateBpm = null,
                unitNote = unitNote,
                macSuffix = suffix,
                recordId = "idupi-scale-${family.name.lowercase()}-${suffix ?: "na"}-$now",
            )
        )
    }

    private fun deliverS200(frame: MiBeaconFrame, payload: ByteArray) {
        val reading = MiBeaconCrypto.decodeWeight(payload) ?: return
        val now = nowSeconds()
        val timestamp = saneTimestamp(reading.timestampSeconds, now)
        deliver(
            ScaleMeasurement(
                family = ScaleFamily.S200,
                weightKg = reading.weightKg,
                timestampSeconds = timestamp,
                counter = frame.counter,
                profile = reading.profile,
                impedanceOhms = null,
                heartRateBpm = null,
                unitNote = null,
                macSuffix = frame.macSuffix,
                recordId = MiBeaconCrypto.clientRecordId(frame.counter, timestamp),
            )
        )
    }

    private fun deliverS400(
        family: ScaleFamily,
        frame: MiBeaconFrame,
        addressHex: String?,
        payload: ByteArray,
    ) {
        val deviceKey = XiaomiScaleIdentity.deviceKey(
            productId = frame.productId,
            mac = frame.macBytes,
            addressHex = addressHex,
        )
        val reading = assembler.feed(
            deviceKey = deviceKey,
            payload = payload,
            nowMillis = System.currentTimeMillis(),
        )
        lastS400Family = family
        lastS400Frame = frame
        if (reading != null) {
            s400FlushJob?.cancel()
            s400FlushJob = null
            pendingS400Key = null
            deliverS400Reading(family, frame, reading)
            return
        }
        if (!assembler.hasPending(deviceKey)) return
        pendingS400Key = deviceKey
        s400FlushJob?.cancel()
        s400FlushJob = viewModelScope.launch {
            delay(ScalePacketAssembler.DEFAULT_TIMEOUT_MS + 200)
            if (_state.value.measurement != null) return@launch
            val pending = assembler.flush(deviceKey, System.currentTimeMillis())
                ?: return@launch
            deliverS400Reading(family, frame, pending)
        }
    }

    private fun deliverS400Reading(
        family: ScaleFamily,
        frame: MiBeaconFrame,
        reading: S400Reading,
    ) {
        val weight = reading.weightKg ?: return
        val now = nowSeconds()
        val timestamp = saneTimestamp(reading.timestampSeconds, now)
        deliver(
            ScaleMeasurement(
                family = family,
                weightKg = weight,
                timestampSeconds = timestamp,
                counter = frame.counter,
                profile = reading.profile,
                impedanceOhms = reading.impedanceOhms,
                heartRateBpm = reading.heartRateBpm,
                unitNote = null,
                macSuffix = frame.macSuffix,
                recordId = "idupi-${family.name.lowercase()}-${frame.counter}-$timestamp",
            )
        )
    }

    private fun deliver(measurement: ScaleMeasurement) {
        if (_state.value.measurement != null) return
        _state.update { it.copy(measurement = measurement) }
        scanner.stop()
    }

    // --- Key and model messages --------------------------------------------

    private fun applyKeys(loaded: XiaomiBleKeys) {
        keys = loaded
        _state.update {
            it.copy(
                hasBindkey = loaded.defaultKey != null || loaded.byMac.isNotEmpty(),
                hasDefaultKey = loaded.defaultKey != null,
                macKeys = loaded.byMac.size,
            )
        }
    }

    private fun reportMissingKey(mac: ByteArray?) {
        val match = XiaomiScaleIdentity.importedMatch(importedBle, mac)
        setMessage(
            if (match != null) {
                "Esta pesa es «${match.name}» de tu cuenta Xiaomi, pero no tengo su clave. " +
                    "Vuelve a importar la cuenta para traer la clave de su MAC."
            } else {
                ENCRYPTED_MESSAGE
            }
        )
    }

    private fun reportWrongKey(mac: ByteArray?) {
        val match = XiaomiScaleIdentity.importedMatch(importedBle, mac)
        setMessage(
            if (match != null) {
                "La clave de «${match.name}» no descifra esta pesa. Vuelve a importar la cuenta."
            } else {
                "No se pudo descifrar el anuncio. Revisa el bindkey de esta pesa."
            }
        )
    }

    private fun setDetected(family: ScaleFamily, note: String? = null) {
        _state.update { current ->
            if (current.detectedModel == family.displayName &&
                (note == null || current.detectedNote == note)
            ) {
                current
            } else {
                current.copy(detectedModel = family.displayName, detectedNote = note)
            }
        }
    }

    private fun setMessage(text: String) {
        _state.update { if (it.message == text) it else it.copy(message = text) }
    }

    // --- Capture ------------------------------------------------------------

    private fun captureMi(frame: MiBeaconFrame) {
        frameLog.add(
            ScaleFrameRecord(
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
                source = "FE95",
            )
        )
        val family = XiaomiScaleModels.familyForProduct(frame.productId)
        _state.update { current ->
            current.copy(
                frames = frameLog.snapshot(),
                scaleFrames = current.scaleFrames + if (family != null) 1 else 0,
                s200Frames = current.s200Frames + if (family == ScaleFamily.S200) 1 else 0,
                s400Frames = current.s400Frames + if (
                    family == ScaleFamily.S400 || family == ScaleFamily.S400_PRO
                ) 1 else 0,
                encryptedFrames = current.encryptedFrames + if (frame.encrypted) 1 else 0,
                objectFrames = current.objectFrames + if (frame.hasObject) 1 else 0,
                idleFrames = current.idleFrames + if (!frame.hasObject) 1 else 0,
            )
        }
        Log.i(
            TAG,
            "mi frame product=0x%04X family=%s".format(
                frame.productId,
                family?.name ?: "other",
            ),
        )
    }

    private fun capturePlain(serviceUuid: String, data: ByteArray, addressHex: String?) {
        val source = when (serviceUuid.lowercase()) {
            XiaomiScaleModels.SERVICE_MI_SCALE -> "0x181D"
            XiaomiScaleModels.SERVICE_BODY_COMPOSITION -> "0x181B"
            else -> serviceUuid.take(8)
        }
        frameLog.add(
            ScaleFrameRecord(
                productId = 0,
                frameControl = 0,
                counter = 0,
                length = data.size,
                encrypted = false,
                objectId = null,
                macSuffix = suffixOf(addressHex),
                rawHex = data.joinToString("") { "%02x".format(it) },
                isS200 = false,
                capturedAtMillis = System.currentTimeMillis(),
                source = source,
            )
        )
        _state.update {
            it.copy(
                frames = frameLog.snapshot(),
                scaleFrames = it.scaleFrames + 1,
                plainFrames = it.plainFrames + 1,
            )
        }
        Log.i(TAG, "plain frame source=$source length=${data.size}")
    }

    // --- Scan lifecycle -----------------------------------------------------

    private fun onScanStopped(reason: String?) {
        countdown?.cancel()
        countdown = null
        s400FlushJob?.cancel()
        s400FlushJob = null
        flushPendingS400()
        val current = _state.value
        val message = when {
            reason != null -> reason
            current.measurement != null -> current.message
            current.scaleFrames == 0 -> NO_SCALE_MESSAGE
            current.detectedNote != null -> current.detectedNote
            current.message != null -> current.message
            current.encryptedFrames > 0 -> ENCRYPTED_MESSAGE
            else -> "No se pudo leer el peso. Vuelve a pesarte."
        }
        Log.i(
            TAG,
            "scan stopped frames=${current.frames.size} scale=${current.scaleFrames} " +
                "plain=${current.plainFrames} s200=${current.s200Frames} " +
                "s400=${current.s400Frames} encrypted=${current.encryptedFrames}",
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

    /** A weight whose S400 final packet never arrived is still a reading. */
    private fun flushPendingS400() {
        val key = pendingS400Key ?: return
        pendingS400Key = null
        if (_state.value.measurement != null) return
        val frame = lastS400Frame ?: return
        val pending = assembler.takePending(key) ?: return
        deliverS400Reading(lastS400Family, frame, pending)
    }

    override fun onCleared() {
        countdown?.cancel()
        s400FlushJob?.cancel()
        scanner.stop()
        super.onCleared()
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    /** Guards a device clock that disagrees with the phone. */
    private fun saneTimestamp(value: Long, now: Long): Long =
        value.takeIf { it in MIN_PLAUSIBLE_EPOCH..(now + DAY_SECONDS) } ?: now

    private fun suffixOf(addressHex: String?): String? {
        val parts = addressHex?.split(':') ?: return null
        if (parts.size != 6) return null
        return parts.takeLast(2).joinToString(":").uppercase()
    }

    private companion object {
        const val TAG = "IdupiScale"
        const val MIN_PLAUSIBLE_EPOCH = 1_577_836_800L // 2020-01-01
        const val DAY_SECONDS = 86_400L

        const val ENCRYPTED_MESSAGE =
            "La pesa envía el peso cifrado. Importa la clave de su MAC desde Ajustes > " +
                "Cuentas > Xiaomi o pega el bindkey de 32 caracteres."

        const val NO_SCALE_MESSAGE =
            "No se detectó ninguna pesa Xiaomi. Acércala al teléfono y vuelve a intentar."

        const val PLAINTEXT_MESSAGE =
            "La pesa envió una lectura sin cifrar; IDUPI la ignora hasta recibir una " +
                "lectura autenticada."

        const val S800_NOTE = "Solo captura: este modelo no tiene lectura verificada."
    }
}
