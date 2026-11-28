package com.idupi.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.xiaomi.cloud.LoginResult
import com.idupi.app.data.xiaomi.cloud.OkHttpXiaomiTransport
import com.idupi.app.data.xiaomi.cloud.PasswordLoginResult
import com.idupi.app.data.xiaomi.cloud.QrStartResult
import com.idupi.app.data.xiaomi.cloud.XiaomiCloudClient
import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.cloud.XiaomiExtractorParser
import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.data.xiaomi.cloud.XiaomiLoginClient
import com.idupi.app.data.xiaomi.cloud.XiaomiSession
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class XiaomiAccountStage {
    IDLE,
    QR,
    PASSWORD,
    CAPTCHA,
    EMAIL_CODE,
    SCANNING,
    CANDIDATES,
}

/**
 * State of Ajustes > Cuenta Xiaomi.
 *
 * Transient login data (password, its hash, ssecurity, serviceToken, raw
 * responses) never enters this state or the disk. The QR image and link live in
 * memory only while the screen polls.
 */
data class XiaomiAccountState(
    val stage: XiaomiAccountStage = XiaomiAccountStage.IDLE,
    val qrImage: ByteArray? = null,
    val loginUrl: String? = null,
    val captchaImage: ByteArray? = null,
    val captchaWrongCode: Boolean = false,
    val candidates: List<XiaomiDeviceCandidate> = emptyList(),
    val selectedDids: Set<String> = emptySet(),
    val importedDevices: List<XiaomiStoredDevice> = emptyList(),
    val storedKeys: XiaomiBleKeys = XiaomiBleKeys(),
    val scanProgress: String? = null,
    val message: String? = null,
    val error: Boolean = false,
    val busy: Boolean = false,
)

sealed interface XiaomiImportOutcome {
    data class Saved(val message: String) : XiaomiImportOutcome
    data class Failed(val message: String) : XiaomiImportOutcome
}

/**
 * "Cuenta Xiaomi": links an account through the unofficial Xiaomi API (QR first,
 * password second), imports the selected devices and keeps only the device
 * keys, encrypted on this phone. The login session and the QR link are dropped
 * as soon as the device scan finishes.
 */
class XiaomiAccountViewModel(application: Application) : AndroidViewModel(application) {

    private val deviceStore = XiaomiDeviceStore(application)
    private val keyStore = XiaomiBleKeyStore(application)

    private var loginClient: XiaomiLoginClient? = null
    private var loginJob: Job? = null
    private var scanJob: Job? = null

    private val _state = MutableStateFlow(XiaomiAccountState())
    val state: StateFlow<XiaomiAccountState> = _state.asStateFlow()

    init {
        refreshStored()
    }

    // --- Stored data --------------------------------------------------------

    fun refreshStored() {
        viewModelScope.launch {
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update { it.copy(importedDevices = devices, storedKeys = keys) }
        }
    }

    // --- Login --------------------------------------------------------------

    fun startQrLogin() {
        cancelJobs()
        val client = newLoginClient()
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.QR,
                qrImage = null,
                loginUrl = null,
                captchaImage = null,
                captchaWrongCode = false,
                message = null,
                error = false,
                busy = true,
            )
        }
        loginJob = viewModelScope.launch {
            val start = try {
                withContext(Dispatchers.IO) { client.startQrLogin() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                QrStartResult.Failure(QR_UNAVAILABLE)
            }
            when (start) {
                is QrStartResult.Failure -> fail(start.message)
                is QrStartResult.Ready -> {
                    _state.update {
                        it.copy(
                            qrImage = start.challenge.image,
                            loginUrl = start.challenge.loginUrl,
                            busy = false,
                        )
                    }
                    val result = try {
                        withContext(Dispatchers.IO) { client.awaitQrLogin(start.challenge) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        LoginResult.Failure(QR_UNAVAILABLE)
                    }
                    when (result) {
                        is LoginResult.Success -> scanDevices(result.session)
                        is LoginResult.Failure -> fail(result.message)
                    }
                }
            }
        }
    }

    fun startPasswordLogin(email: String, password: String) {
        if (email.isBlank() || password.isBlank()) {
            _state.update {
                it.copy(
                    message = "Escribe el correo y la contraseña de la cuenta.",
                    error = true,
                )
            }
            return
        }
        cancelJobs()
        val client = newLoginClient()
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.PASSWORD,
                qrImage = null,
                loginUrl = null,
                captchaImage = null,
                captchaWrongCode = false,
                message = null,
                error = false,
                busy = true,
            )
        }
        loginJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { client.loginWithPassword(email, password) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PasswordLoginResult.Failure(PASSWORD_UNAVAILABLE)
            }
            handlePasswordResult(result)
        }
    }

    fun submitCaptcha(code: String) {
        if (code.isBlank()) return
        val client = loginClient
            ?: return fail("La sesión del captcha venció. Vuelve a iniciar sesión.")
        _state.update { it.copy(busy = true, message = null, error = false) }
        loginJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { client.submitCaptcha(code) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PasswordLoginResult.Failure(PASSWORD_UNAVAILABLE)
            }
            handlePasswordResult(result)
        }
    }

    fun submitEmailCode(code: String) {
        if (code.isBlank()) return
        val client = loginClient
            ?: return fail("La verificación por correo venció. Vuelve a iniciar sesión.")
        _state.update { it.copy(busy = true, message = null, error = false) }
        loginJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { client.submitEmailCode(code) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PasswordLoginResult.Failure(PASSWORD_UNAVAILABLE)
            }
            handlePasswordResult(result)
        }
    }

    fun cancelLogin() {
        cancelJobs()
        loginClient = null
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.IDLE,
                qrImage = null,
                loginUrl = null,
                captchaImage = null,
                captchaWrongCode = false,
                scanProgress = null,
                busy = false,
                message = null,
                error = false,
            )
        }
    }

    private fun handlePasswordResult(result: PasswordLoginResult) {
        when (result) {
            is PasswordLoginResult.Success -> scanDevices(result.session)
            is PasswordLoginResult.CaptchaRequired -> {
                _state.update {
                    it.copy(
                        stage = XiaomiAccountStage.CAPTCHA,
                        captchaImage = result.image,
                        captchaWrongCode = result.wrongCode,
                        busy = false,
                        message = if (result.wrongCode) {
                            "El captcha no coincide. Escribe el nuevo código."
                        } else {
                            null
                        },
                        error = result.wrongCode,
                    )
                }
            }
            is PasswordLoginResult.EmailCodeRequired -> {
                _state.update {
                    it.copy(
                        stage = XiaomiAccountStage.EMAIL_CODE,
                        busy = false,
                        message = "Xiaomi envió un código al correo de la cuenta.",
                        error = false,
                    )
                }
            }
            is PasswordLoginResult.Failure -> fail(result.message)
        }
    }

    // --- Device scan and import --------------------------------------------

    private fun scanDevices(session: XiaomiSession) {
        scanJob?.cancel()
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.SCANNING,
                scanProgress = "0/8",
                busy = true,
                message = null,
                error = false,
            )
        }
        scanJob = viewModelScope.launch {
            val client = XiaomiCloudClient(OkHttpXiaomiTransport())
            val result = try {
                withContext(Dispatchers.IO) {
                    client.fetchAllDevices(session) { progress ->
                        _state.update {
                            it.copy(scanProgress = "${progress.index + 1}/${progress.total}")
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fail(e.message ?: SCAN_FAILED)
                return@launch
            } finally {
                loginClient = null
            }

            val candidates = result.devices
            _state.update {
                it.copy(
                    stage = if (candidates.isEmpty()) {
                        XiaomiAccountStage.IDLE
                    } else {
                        XiaomiAccountStage.CANDIDATES
                    },
                    candidates = candidates,
                    selectedDids = candidates.map { candidate -> candidate.did }.toSet(),
                    scanProgress = null,
                    busy = false,
                    message = when {
                        candidates.isNotEmpty() -> "Se encontraron ${candidates.size} dispositivos."
                        result.failedRegions > 0 ->
                            "No se encontraron dispositivos. Algunas regiones no respondieron."
                        else -> "La cuenta no tiene dispositivos Xiaomi."
                    },
                    error = false,
                )
            }
            XiaomiLog.info(TAG, "scan completed devices=${candidates.size} failedRegions=${result.failedRegions}")
        }
    }

    fun toggleCandidate(did: String, selected: Boolean) {
        _state.update { current ->
            current.copy(
                selectedDids = if (selected) {
                    current.selectedDids + did
                } else {
                    current.selectedDids - did
                },
            )
        }
    }

    fun setAllCandidatesSelected(selected: Boolean) {
        _state.update { current ->
            current.copy(
                selectedDids = if (selected) {
                    current.candidates.map { it.did }.toSet()
                } else {
                    emptySet()
                },
            )
        }
    }

    fun importSelected() {
        val chosen = _state.value.candidates.filter { it.did in _state.value.selectedDids }
        if (chosen.isEmpty()) {
            _state.update {
                it.copy(message = "Elige al menos un dispositivo.", error = true)
            }
            return
        }
        _state.update { it.copy(busy = true, message = null, error = false) }
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) { importCandidates(chosen) }
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update {
                it.copy(
                    stage = XiaomiAccountStage.IDLE,
                    candidates = emptyList(),
                    selectedDids = emptySet(),
                    importedDevices = devices,
                    storedKeys = keys,
                    busy = false,
                    message = when (outcome) {
                        is XiaomiImportOutcome.Saved -> outcome.message
                        is XiaomiImportOutcome.Failed -> outcome.message
                    },
                    error = outcome is XiaomiImportOutcome.Failed,
                )
            }
        }
    }

    private fun importCandidates(chosen: List<XiaomiDeviceCandidate>): XiaomiImportOutcome {
        val devicesSaved = deviceStore.upsert(chosen.map { it.toStored() })
        if (!devicesSaved) {
            return XiaomiImportOutcome.Failed("No se pudieron guardar los dispositivos en este teléfono.")
        }
        var savedKeys = 0
        var skippedKeys = 0
        for (candidate in chosen) {
            val keyHex = candidate.beaconKey
            if (!candidate.isBluetooth || keyHex.isNullOrBlank()) continue
            val key = XiaomiBleKeyStore.parseKeyHex(keyHex)
            if (key == null || candidate.mac.isBlank()) {
                skippedKeys += 1
                continue
            }
            if (keyStore.saveForMac(candidate.mac, key)) {
                savedKeys += 1
            } else {
                skippedKeys += 1
            }
        }
        val message = buildString {
            append("Se importaron ${chosen.size} dispositivos")
            if (savedKeys > 0) append(" y $savedKeys llaves")
            append(".")
            if (skippedKeys > 0) {
                append(" $skippedKeys llaves no se guardaron porque el dispositivo no trae MAC válida.")
            }
        }
        return XiaomiImportOutcome.Saved(message)
    }

    // --- Extractor text and manual keys ------------------------------------

    fun parseExtractor(text: String) {
        val candidates = XiaomiExtractorParser.parse(text)
        if (candidates.isEmpty()) {
            _state.update {
                it.copy(
                    message = "No se encontraron dispositivos en el texto. Revisa que sea la salida completa.",
                    error = true,
                )
            }
            return
        }
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.CANDIDATES,
                candidates = candidates,
                selectedDids = candidates.map { candidate -> candidate.did }.toSet(),
                message = "Se encontraron ${candidates.size} dispositivos.",
                error = false,
            )
        }
    }

    fun addManualKey(macText: String, keyText: String) {
        val key = XiaomiBleKeyStore.parseKeyHex(keyText)
        if (key == null) {
            _state.update {
                it.copy(
                    message = "La llave debe tener 32 caracteres hexadecimales.",
                    error = true,
                )
            }
            return
        }
        val mac = macText.trim().ifBlank { null }
        if (mac != null && XiaomiBleKeyStore.normalizeMac(mac) == null) {
            _state.update {
                it.copy(message = "La MAC no es válida.", error = true)
            }
            return
        }
        viewModelScope.launch {
            val saved = withContext(Dispatchers.IO) { keyStore.saveForMac(mac, key) }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update {
                it.copy(
                    storedKeys = keys,
                    message = if (saved) {
                        "Llave guardada en este teléfono."
                    } else {
                        "No se pudo guardar la llave."
                    },
                    error = !saved,
                )
            }
        }
    }

    fun removeDevice(did: String) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val device = deviceStore.load().firstOrNull { it.did == did }
                deviceStore.remove(did)
                if (device != null && device.mac.isNotBlank()) {
                    keyStore.remove(device.mac)
                }
            }
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update {
                it.copy(
                    importedDevices = devices,
                    storedKeys = keys,
                    message = "Dispositivo quitado.",
                    error = false,
                )
            }
        }
    }

    fun removeKey(mac: String?) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { keyStore.remove(mac) }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update {
                it.copy(
                    storedKeys = keys,
                    message = "Llave quitada.",
                    error = false,
                )
            }
        }
    }

    fun clearMessage() {
        _state.update { it.copy(message = null, error = false) }
    }

    // --- Internals ----------------------------------------------------------

    private fun newLoginClient(): XiaomiLoginClient {
        val client = XiaomiLoginClient(OkHttpXiaomiTransport())
        loginClient = client
        return client
    }

    private fun fail(message: String) {
        loginClient = null
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.IDLE,
                qrImage = null,
                loginUrl = null,
                captchaImage = null,
                captchaWrongCode = false,
                scanProgress = null,
                busy = false,
                message = message,
                error = true,
            )
        }
    }

    private fun cancelJobs() {
        loginJob?.cancel()
        loginJob = null
        scanJob?.cancel()
        scanJob = null
    }

    override fun onCleared() {
        cancelJobs()
        loginClient = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "IdupiXiaomiAccount"
        const val QR_UNAVAILABLE = "No se pudo conectar con Xiaomi. Revisa la conexión."
        const val PASSWORD_UNAVAILABLE = "No se pudo iniciar sesión. Revisa la conexión."
        const val SCAN_FAILED = "No se pudieron leer los dispositivos de la cuenta."
    }
}
