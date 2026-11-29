package com.idupi.app.viewmodel

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.connection.ConnectionStorage
import com.idupi.app.data.xiaomi.XiaomiImporter
import com.idupi.app.data.xiaomi.cloud.LoginResult
import com.idupi.app.data.xiaomi.cloud.OkHttpXiaomiTransport
import com.idupi.app.data.xiaomi.cloud.PasswordLoginResult
import com.idupi.app.data.xiaomi.cloud.QrStartResult
import com.idupi.app.data.xiaomi.cloud.XiaomiCloudClient
import com.idupi.app.data.xiaomi.cloud.XiaomiDeviceCandidate
import com.idupi.app.data.xiaomi.cloud.XiaomiDiag
import com.idupi.app.data.xiaomi.cloud.XiaomiExtractorParser
import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.data.xiaomi.cloud.XiaomiLoginClient
import com.idupi.app.data.xiaomi.cloud.XiaomiSession
import com.idupi.app.data.xiaomi.cloud.XiaomiWebChallengeType
import com.idupi.app.data.xiaomi.pclink.KtorXiaomiPcLinkTransport
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkApi
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkClient
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkErrors
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkException
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkMachine
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkMethod
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkPhase
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkStart
import com.idupi.app.data.xiaomi.pclink.XiaomiPcLinkUi
import com.idupi.app.data.xiaomi.store.XiaomiAccountMetaStore
import com.idupi.app.data.xiaomi.store.XiaomiBleKeyStore
import com.idupi.app.data.xiaomi.store.XiaomiBleKeys
import com.idupi.app.data.xiaomi.store.XiaomiDeviceStore
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class XiaomiAccountStage {
    IDLE,
    QR,
    PASSWORD,
    CAPTCHA,
    SCANNING,
    CANDIDATES,
}

/**
 * Requests the in-app WebView for a Xiaomi verification the password flow
 * could not complete (T8). The screen opens [url] and keeps the challenge type
 * for the diagnostics.
 */
data class XiaomiWebLoginRequest(
    val url: String,
    val challengeType: XiaomiWebChallengeType,
    val ickCookie: String? = null,
)

/**
 * State of Ajustes > Cuentas > Xiaomi.
 *
 * Transient login data (password, its hash, ssecurity, serviceToken, raw
 * responses, cookies) never enters this state or the disk. The QR image and
 * link live in memory only while the screen polls.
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
    val webLoginRequest: XiaomiWebLoginRequest? = null,
    val browserLoginUrl: String? = null,
    val lastImportAtMillis: Long? = null,
    /** The saved PC profile allows the "Vincular con ayuda del PC" route (T9). */
    val pcLinkAvailable: Boolean = false,
    /** One PC-assisted link in flight, or its terminal card (T9). */
    val pcLink: XiaomiPcLinkUi? = null,
    val message: String? = null,
    val error: Boolean = false,
    val busy: Boolean = false,
)

/**
 * "Cuentas > Xiaomi": links an account through the PC (T9, primary) or Xiaomi's
 * own login page in an in-app WebView (T8, kept as experimental), imports the
 * selected devices and keeps only the device keys, encrypted on this phone.
 * The login session, the cookies, the QR link and the PC link URL are dropped
 * as soon as the device scan finishes.
 */
class XiaomiAccountViewModel(application: Application) : AndroidViewModel(application) {

    private val deviceStore = XiaomiDeviceStore(application)
    private val keyStore = XiaomiBleKeyStore(application)
    private val metaStore = XiaomiAccountMetaStore(application)
    private val connectionStorage = ConnectionStorage(application)

    private var loginClient: XiaomiLoginClient? = null
    private var loginJob: Job? = null
    private var scanJob: Job? = null
    private var pcLinkJob: Job? = null

    /** The link this phone already claimed, so a late READY cannot claim twice. */
    private var claimedPcLinkId: String? = null

    private val _state = MutableStateFlow(XiaomiAccountState())
    val state: StateFlow<XiaomiAccountState> = _state.asStateFlow()

    init {
        refreshStored()
        refreshPcLinkAvailability()
    }

    // --- Stored data --------------------------------------------------------

    fun refreshStored() {
        viewModelScope.launch {
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            val lastImport = withContext(Dispatchers.IO) { metaStore.lastImportAtMillis() }
            _state.update {
                it.copy(
                    importedDevices = devices,
                    storedKeys = keys,
                    lastImportAtMillis = lastImport,
                )
            }
        }
    }

    // --- PC-assisted link (T9) ----------------------------------------------

    /** Whether the saved connection profile can offer the PC route at all. */
    fun refreshPcLinkAvailability() {
        _state.update { it.copy(pcLinkAvailable = connectionStorage.hasConfiguredServer()) }
    }

    /**
     * The Xiaomi screen opened: resume an agent-started link (T9). The link
     * lives on the PC, so it is discovered with GET /link/active; the contract's
     * 404 is a quiet "no link", not an error shown to the owner.
     */
    fun refreshActiveLink() {
        refreshPcLinkAvailability()
        if (!_state.value.pcLinkAvailable) return
        if (_state.value.pcLink != null) return
        if (pcLinkJob?.isActive == true) return
        pcLinkJob = viewModelScope.launch {
            val client = pcLinkClient() ?: return@launch
            val active = try {
                withContext(Dispatchers.IO) { client.activeLink() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (active == null) return@launch
            adoptPcLink(active, resumed = true)
            pollPcLink(client)
        }
    }

    /**
     * "Conectar"/"Volver a importar" from the Cuentas hub lands here: only an
     * existing link is resumed. A link this phone starts needs the account
     * credentials, so the owner gets the form instead of a silent start.
     */
    fun startOrResumePcLink() = refreshActiveLink()

    /**
     * "Vincular con ayuda del PC" (T9, recommended): start a password-driven
     * link and hand the credentials to the PC once. The values live only in
     * this call's stack: they are never copied into [XiaomiAccountState],
     * persisted or logged.
     */
    fun startPcLink(username: String, password: String) {
        refreshPcLinkAvailability()
        if (!_state.value.pcLinkAvailable) {
            _state.update { it.copy(message = PC_NEEDS_CONNECTION, error = true) }
            return
        }
        if (username.isBlank() || password.isBlank()) {
            _state.update { it.copy(message = PC_NEEDS_USERNAME_PASSWORD, error = true) }
            return
        }
        pcLinkJob?.cancel()
        pcLinkJob = viewModelScope.launch {
            val client = pcLinkClient() ?: return@launch
            startPcLinkWith(client, username, password)
        }
    }

    private suspend fun startPcLinkWith(
        client: XiaomiPcLinkApi,
        username: String,
        password: String,
    ) {
        _state.update {
            it.copy(
                pcLink = null,
                candidates = emptyList(),
                selectedDids = emptySet(),
                message = null,
                error = false,
                busy = true,
            )
        }
        val link = try {
            withContext(Dispatchers.IO) { client.startLink(XiaomiPcLinkMethod.PASSWORD) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update {
                it.copy(busy = false, message = XiaomiPcLinkErrors.message(e), error = true)
            }
            return
        }
        adoptPcLink(link, resumed = false)
        try {
            withContext(Dispatchers.IO) {
                client.submitCredentials(link.linkId, username, password)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: XiaomiPcLinkException.Gone) {
            updatePcLink(XiaomiPcLinkMachine.gone(_state.value.pcLink ?: return))
            return
        } catch (e: Exception) {
            val current = _state.value.pcLink ?: return
            if (XiaomiPcLinkErrors.meansServerHasNoPasswordRoute(e)) {
                // Legacy QR-only server (the landed build): open its login page
                // and keep the same link, instead of failing the owner.
                XiaomiDiag.pcLinkLegacyQr()
                updatePcLink(XiaomiPcLinkMachine.browserFallback(current))
                pollPcLink(client)
            } else {
                updatePcLink(XiaomiPcLinkMachine.failed(current, XiaomiPcLinkErrors.message(e)))
            }
            return
        }
        pollPcLink(client)
    }

    /** The account form of a link the agent started (or a retry). */
    fun submitPcCredentials(username: String, password: String) {
        if (username.isBlank() || password.isBlank()) {
            _state.update { it.copy(message = PC_NEEDS_USERNAME_PASSWORD, error = true) }
            return
        }
        val link = _state.value.pcLink ?: return
        submitPcInput(link) { client -> client.submitCredentials(link.linkId, username, password) }
    }

    /** The email 2FA code the PC asked for. */
    fun submitPcCode(code: String) {
        if (code.isBlank()) {
            _state.update { it.copy(message = PC_NEEDS_CODE, error = true) }
            return
        }
        val link = _state.value.pcLink ?: return
        submitPcInput(link) { client -> client.submitCode(link.linkId, code) }
    }

    /** The captcha answer the PC asked for. */
    fun submitPcCaptcha(code: String) {
        if (code.isBlank()) {
            _state.update { it.copy(message = PC_NEEDS_CAPTCHA, error = true) }
            return
        }
        val link = _state.value.pcLink ?: return
        submitPcInput(link) { client -> client.submitCaptcha(link.linkId, code) }
    }

    /**
     * Sends one secret-bearing answer to the PC. The value is captured by the
     * lambda and never copied into the state, a preference or a log.
     */
    private fun submitPcInput(
        link: XiaomiPcLinkUi,
        call: suspend (XiaomiPcLinkApi) -> Unit,
    ) {
        _state.update { it.copy(busy = true, message = null, error = false) }
        viewModelScope.launch {
            val client = pcLinkClient() ?: return@launch
            try {
                withContext(Dispatchers.IO) { call(client) }
                _state.update { it.copy(busy = false) }
                resumePcPollingIfNeeded(client)
            } catch (e: CancellationException) {
                throw e
            } catch (e: XiaomiPcLinkException.NotFound) {
                updatePcLink(XiaomiPcLinkMachine.gone(_state.value.pcLink ?: link))
            } catch (e: XiaomiPcLinkException.Gone) {
                updatePcLink(XiaomiPcLinkMachine.gone(_state.value.pcLink ?: link))
            } catch (e: Exception) {
                updatePcLink(
                    XiaomiPcLinkMachine.failed(
                        _state.value.pcLink ?: link,
                        XiaomiPcLinkErrors.message(e),
                    ),
                )
            }
        }
    }

    private fun resumePcPollingIfNeeded(client: XiaomiPcLinkApi) {
        val link = _state.value.pcLink ?: return
        if (!link.active) return
        if (pcLinkJob?.isActive == true) return
        pcLinkJob = viewModelScope.launch { pollPcLink(client) }
    }

    /** The phone opened the login page once; the card can open it again. */
    fun pcLinkLoginOpened() {
        _state.update { state ->
            val link = state.pcLink ?: return@update state
            state.copy(pcLink = link.copy(openLoginRequested = false))
        }
    }

    /** "Cancelar" from the card: DELETE the link on the PC and forget it here. */
    fun cancelPcLink() {
        val link = _state.value.pcLink ?: return
        pcLinkJob?.cancel()
        pcLinkJob = null
        _state.update { it.copy(pcLink = null, busy = false) }
        if (link.phase == XiaomiPcLinkPhase.CLAIMED || link.phase == XiaomiPcLinkPhase.EXPIRED) {
            return
        }
        viewModelScope.launch {
            val client = pcLinkClient() ?: return@launch
            runCatching { withContext(Dispatchers.IO) { client.cancel(link.linkId) } }
            XiaomiDiag.pcLinkCancelled()
        }
    }

    /** Close a failed/expired card without touching the PC. */
    fun dismissPcLink() {
        pcLinkJob?.cancel()
        pcLinkJob = null
        _state.update { it.copy(pcLink = null, busy = false) }
    }

    private fun adoptPcLink(link: XiaomiPcLinkStart, resumed: Boolean) {
        claimedPcLinkId = null
        _state.update {
            it.copy(
                pcLink = XiaomiPcLinkMachine.started(link, resumed),
                pcLinkAvailable = true,
                busy = false,
                message = null,
                error = false,
            )
        }
        XiaomiDiag.pcLinkStarted(resumed)
    }

    /**
     * Polls GET /link/:id while the PC scans, then claims once. The link is one
     * shot: [claimedPcLinkId] and the machine's sticky CLAIMED phase both stop a
     * second claim even if a stale READY arrives while the claim is in flight.
     */
    private suspend fun pollPcLink(client: XiaomiPcLinkApi) {
        val deadline = System.currentTimeMillis() + PC_LINK_TTL_MS
        var failures = 0
        var lastPhase: XiaomiPcLinkPhase? = null
        while (currentCoroutineContext().isActive) {
            val session = _state.value.pcLink ?: return
            if (session.terminal) return
            if (System.currentTimeMillis() > deadline) {
                updatePcLink(XiaomiPcLinkMachine.failed(session, PC_LINK_EXPIRED))
                return
            }
            delay(PC_LINK_POLL_MILLIS)
            val status = try {
                withContext(Dispatchers.IO) { client.status(session.linkId) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: XiaomiPcLinkException.NotFound) {
                updatePcLink(XiaomiPcLinkMachine.gone(session))
                return
            } catch (e: XiaomiPcLinkException.Gone) {
                updatePcLink(XiaomiPcLinkMachine.gone(session))
                return
            } catch (e: Exception) {
                failures += 1
                if (failures >= PC_LINK_MAX_FAILURES) {
                    updatePcLink(XiaomiPcLinkMachine.failed(session, XiaomiPcLinkErrors.message(e)))
                    return
                }
                continue
            }
            failures = 0
            val updated = XiaomiPcLinkMachine.applyStatus(session, status)
            updatePcLink(updated)
            if (updated.phase != lastPhase) {
                XiaomiDiag.pcLinkState(
                    state = XiaomiPcLinkPhase.logName(status.state),
                    regionsDone = updated.regionsDone,
                    regionsTotal = updated.regionsTotal,
                    deviceCount = updated.deviceCount,
                )
                lastPhase = updated.phase
            }
            if (updated.isClaimable) {
                claimPcLink(client, updated)
                return
            }
            if (!updated.active) return
        }
    }

    private suspend fun claimPcLink(client: XiaomiPcLinkApi, session: XiaomiPcLinkUi) {
        if (claimedPcLinkId == session.linkId) return
        claimedPcLinkId = session.linkId
        val claim = try {
            withContext(Dispatchers.IO) { client.claim(session.linkId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: XiaomiPcLinkException.NotFound) {
            updatePcLink(XiaomiPcLinkMachine.gone(session))
            return
        } catch (e: XiaomiPcLinkException.Gone) {
            updatePcLink(XiaomiPcLinkMachine.gone(session))
            return
        } catch (e: Exception) {
            updatePcLink(XiaomiPcLinkMachine.failed(session, XiaomiPcLinkErrors.message(e)))
            return
        }
        val candidates = claim.devices.map { it.toCandidate() }
        XiaomiDiag.pcLinkClaimed(candidates.size)
        _state.update {
            it.copy(
                pcLink = XiaomiPcLinkMachine.claimed(session, claim),
                stage = if (candidates.isEmpty()) {
                    XiaomiAccountStage.IDLE
                } else {
                    XiaomiAccountStage.CANDIDATES
                },
                candidates = candidates,
                selectedDids = candidates.map { candidate -> candidate.did }.toSet(),
                busy = false,
                message = when {
                    candidates.isNotEmpty() -> "Se encontraron ${candidates.size} dispositivos."
                    else -> "La cuenta no tiene dispositivos Xiaomi."
                },
                error = false,
            )
        }
    }

    private fun updatePcLink(link: XiaomiPcLinkUi) {
        _state.update { it.copy(pcLink = link, busy = false) }
    }

    private suspend fun pcLinkClient(): XiaomiPcLinkApi? = withContext(Dispatchers.IO) {
        // Reading the profile decrypts the bearer token; keep it off the main thread.
        val profile = connectionStorage.getProfile() ?: return@withContext null
        if (profile.host.isBlank()) return@withContext null
        XiaomiPcLinkClient(KtorXiaomiPcLinkTransport(profile))
    }

    // --- WebView login (primary) --------------------------------------------

    /**
     * The WebView read `passToken` and `userId`; complete the session outside
     * the WebView and run the same region scan the other routes use.
     */
    fun startPassTokenLogin(passToken: String, userId: String, deviceId: String?) {
        cancelJobs()
        val client = newLoginClient()
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.SCANNING,
                scanProgress = "0/8",
                busy = true,
                webLoginRequest = null,
                message = null,
                error = false,
            )
        }
        loginJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    client.loginWithPassToken(passToken, userId, deviceId)
                }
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

    /** A password challenge the state machine could not finish is done in the WebView. */
    fun consumeWebLoginRequest() {
        _state.update { it.copy(webLoginRequest = null) }
    }

    fun browserLoginOpened() {
        _state.update { it.copy(browserLoginUrl = null) }
    }

    // --- QR and password (secondary) ---------------------------------------

    fun startQrLogin() = startQrLogin(openInBrowser = false)

    /** Google blocks sign-in inside WebViews; this route finishes it in a browser. */
    fun startQrLoginInBrowser() = startQrLogin(openInBrowser = true)

    private fun startQrLogin(openInBrowser: Boolean) {
        cancelJobs()
        val client = newLoginClient()
        _state.update {
            it.copy(
                stage = XiaomiAccountStage.QR,
                qrImage = null,
                loginUrl = null,
                captchaImage = null,
                captchaWrongCode = false,
                webLoginRequest = null,
                browserLoginUrl = null,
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
                            browserLoginUrl = if (openInBrowser) {
                                start.challenge.loginUrl
                            } else {
                                null
                            },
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
                webLoginRequest = null,
                browserLoginUrl = null,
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
            is PasswordLoginResult.WebChallengeRequired -> {
                XiaomiDiag.challenge(result.type)
                _state.update {
                    it.copy(
                        stage = XiaomiAccountStage.IDLE,
                        webLoginRequest = XiaomiWebLoginRequest(
                            url = result.url,
                            challengeType = result.type,
                            ickCookie = result.ickCookie,
                        ),
                        busy = false,
                        message = null,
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
            val imported = withContext(Dispatchers.IO) {
                XiaomiImporter.import(deviceStore, keyStore, chosen).also { result ->
                    if (result != null) {
                        metaStore.recordImport(System.currentTimeMillis())
                    }
                }
            }
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            val lastImport = withContext(Dispatchers.IO) { metaStore.lastImportAtMillis() }
            claimedPcLinkId = null
            _state.update {
                it.copy(
                    stage = XiaomiAccountStage.IDLE,
                    candidates = emptyList(),
                    selectedDids = emptySet(),
                    importedDevices = devices,
                    storedKeys = keys,
                    lastImportAtMillis = lastImport,
                    // The PC link was claimed and imported: its card is gone.
                    pcLink = null,
                    busy = false,
                    message = when (imported) {
                        null -> "No se pudieron guardar los dispositivos en este teléfono."
                        else -> XiaomiImporter.message(imported)
                    },
                    error = imported == null,
                )
            }
        }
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
            val saved = withContext(Dispatchers.IO) {
                keyStore.saveForMac(mac, key).also { ok ->
                    if (ok) metaStore.recordImport(System.currentTimeMillis())
                }
            }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            val lastImport = withContext(Dispatchers.IO) { metaStore.lastImportAtMillis() }
            _state.update {
                it.copy(
                    storedKeys = keys,
                    lastImportAtMillis = lastImport,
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

    /** "Quitar" from Ajustes > Cuentas: drop every imported device and key. */
    fun removeAllXiaomi() {
        val link = _state.value.pcLink
        cancelJobs()
        pcLinkJob?.cancel()
        pcLinkJob = null
        loginClient = null
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                deviceStore.clear()
                keyStore.clear()
                metaStore.clear()
                if (link != null &&
                    link.phase != XiaomiPcLinkPhase.CLAIMED &&
                    link.phase != XiaomiPcLinkPhase.EXPIRED
                ) {
                    pcLinkClient()?.let { client ->
                        runCatching { client.cancel(link.linkId) }
                    }
                }
            }
            val devices = withContext(Dispatchers.IO) { deviceStore.load() }
            val keys = withContext(Dispatchers.IO) { keyStore.loadAll() }
            _state.update {
                it.copy(
                    stage = XiaomiAccountStage.IDLE,
                    qrImage = null,
                    loginUrl = null,
                    captchaImage = null,
                    captchaWrongCode = false,
                    candidates = emptyList(),
                    selectedDids = emptySet(),
                    importedDevices = devices,
                    storedKeys = keys,
                    lastImportAtMillis = null,
                    scanProgress = null,
                    webLoginRequest = null,
                    browserLoginUrl = null,
                    pcLink = null,
                    busy = false,
                    message = "Cuenta quitada. Se borraron los dispositivos y las llaves importadas.",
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
                webLoginRequest = null,
                browserLoginUrl = null,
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
        pcLinkJob?.cancel()
        pcLinkJob = null
        loginClient = null
        super.onCleared()
    }

    private companion object {
        const val TAG = "IdupiXiaomiAccount"
        const val QR_UNAVAILABLE = "No se pudo conectar con Xiaomi. Revisa la conexión."
        const val PASSWORD_UNAVAILABLE = "No se pudo iniciar sesión. Revisa la conexión."
        const val SCAN_FAILED = "No se pudieron leer los dispositivos de la cuenta."
        const val PC_NEEDS_CONNECTION =
            "Conecta la PC en Conexión para vincular con su ayuda."
        const val PC_NEEDS_USERNAME_PASSWORD =
            "Escribe tu usuario y clave de Xiaomi para que la PC inicie sesión."
        const val PC_NEEDS_CODE = "Escribe el código que Xiaomi envió a tu correo."
        const val PC_NEEDS_CAPTCHA = "Escribe el código de la imagen del captcha."
        const val PC_LINK_EXPIRED = "El enlace venció. Empieza de nuevo."
        const val PC_LINK_POLL_MILLIS = 2_000L
        const val PC_LINK_MAX_FAILURES = 5
        const val PC_LINK_TTL_MS = 11 * 60 * 1000L
    }
}
