package com.idupi.app.data.vehicle.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import com.idupi.app.BuildConfig
import com.idupi.app.data.car.CarAssistantCoordinator
import com.idupi.app.data.car.CarAudioPolicy
import com.idupi.app.data.inbox.InboxLocalNoticesProvider
import com.idupi.app.data.inbox.ReplyActionRegistry
import com.idupi.app.data.settings.SettingsProvider
import com.idupi.app.data.vehicle.VehicleGarageProvider
import java.io.BufferedInputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.security.PrivateKey
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore

/** Live snapshot of the local phone-host bridge server shown in Vehículo settings. */
data class IduCarBridgeServerStatus(
    val running: Boolean = false,
    val waitingForNetwork: Boolean = false,
    val port: Int = IduCarBridgeProtocol.DEFAULT_PORT,
    val boundIp: String? = null,
    val boundInterface: String? = null,
    val localIps: List<String> = emptyList(),
    val registeredMdns: Boolean = false,
    val pairingOpen: Boolean = false,
    val paired: Boolean = false,
    val lastError: String? = null,
)

/**
 * Hardened local-only HTTP + mDNS bridge server running inside
 * [IduCarBridgeService] when explicitly started by the owner on `PHONE_HOST`.
 *
 * Security invariants enforced:
 *  - Binds ONLY to a local Hotspot/Wi-Fi/Tailscale interface (never `0.0.0.0`, never cellular).
 *  - Verifies peer IPv4 belongs to the bound subnet (or Tailscale `tun*` range).
 *  - One-time ECDH (`secp256r1`) + PIN-bound HMAC pairing with 5-failure global lockout;
 *    neither the PIN nor the derived 256-bit session token ever crosses the wire.
 *  - Non-blocking slot admission + per-IP cap (max 2) + real socket-closing 4s read watchdog.
 */
object IduCarBridgeServer {

    private const val TAG = "IduCarBridgeServer"
    private const val READ_WATCHDOG_MS = 4_000L
    private const val MAX_CONCURRENT_CLIENTS = 8
    private const val MAX_CONCURRENT_PER_IP = 2
    private const val MAX_GLOBAL_PAIR_FAILURES = 5
    private const val MAX_AUTH_FAILURES_PER_IP = 10
    private const val AUTH_WINDOW_MS = 60_000L
    private const val CHALLENGE_TTL_MS = 30_000L
    private const val REPLAY_TTL_MS = 120_000L
    private const val MAX_CHALLENGES = 16
    private const val MAX_REPLAY_NONCES = 256
    private const val MAX_FAILURE_ENTRIES = 64

    private data class BoundInterface(
        val address: Inet4Address,
        val ip: String,
        val prefixLength: Int,
        val name: String,
        val isTun: Boolean,
    )

    private data class PendingChallenge(
        val issuedAtMs: Long,
        val serverPrivateKey: PrivateKey,
        val serverPubKeyB64: String,
    )

    private data class FailureWindow(val windowStartMs: Long, val count: Int)

    private val CELLULAR_PREFIXES = listOf("rmnet", "ccmni", "pdp", "wwan", "v4-rmnet", "epdg", "clat")
    private val HOTSPOT_PREFIXES = listOf("ap", "swlan", "softap", "tether", "wlan1")

    private val lifecycleLock = Any()
    private val securityLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val clientSlots = Semaphore(MAX_CONCURRENT_CLIENTS)
    private val globalPairFailures = AtomicInteger(0)

    private val pendingChallenges = LinkedHashMap<String, PendingChallenge>(MAX_CHALLENGES + 1, 0.75f, false)
    private val usedNonces = LinkedHashMap<String, Long>(MAX_REPLAY_NONCES + 1, 0.75f, false)
    private val authFailures = LinkedHashMap<String, FailureWindow>(MAX_FAILURE_ENTRIES + 1, 0.75f, true)
    private val activeConnectionsPerIp = HashMap<String, Int>()

    private val _status = MutableStateFlow(IduCarBridgeServerStatus())
    val status: StateFlow<IduCarBridgeServerStatus> = _status.asStateFlow()

    @Volatile
    private var activePin: String = ""

    @Volatile
    private var activeToken: String = ""

    @Volatile
    private var activePort: Int = IduCarBridgeProtocol.DEFAULT_PORT

    @Volatile
    private var boundInterface: BoundInterface? = null

    @Volatile
    private var appContext: Context? = null

    /** True while the owner has the Phone Host service active (survives Wi-Fi -> Hotspot drops). */
    @Volatile
    private var hostActive: Boolean = false

    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private var nsdManager: NsdManager? = null
    private var nsdListener: NsdManager.RegistrationListener? = null

    /** Starts (or updates credentials on) the local bridge server bound to one local interface. */
    fun start(context: Context, port: Int, pin: String, token: String): Boolean {
        val validPin = IduCarBridgeProtocol.isValidPinFormat(pin)
        val validToken = IduCarBridgeProtocol.isValidSessionToken(token)
        if (!IduCarBridgeProtocol.isValidPort(port) || (!validPin && !validToken)) {
            _status.update {
                it.copy(
                    running = false,
                    port = port,
                    localIps = localBridgeIpv4Addresses(),
                    lastError = "Genera un PIN o empareja un dispositivo primero.",
                )
            }
            return false
        }
        synchronized(lifecycleLock) {
            appContext = context.applicationContext
            hostActive = true
            activePort = port
            if (pin != activePin && validPin) {
                globalPairFailures.set(0)
            }
            activePin = if (validPin) pin else ""
            activeToken = if (validToken) token else ""

            val existing = serverSocket
            val preferred = selectBindInterface()
            if (existing != null && !existing.isClosed && activePort == port &&
                boundInterface?.ip == preferred?.ip
            ) {
                _status.update {
                    it.copy(
                        running = true,
                        waitingForNetwork = false,
                        localIps = localBridgeIpv4Addresses(),
                        pairingOpen = activePin.isNotEmpty(),
                        paired = activeToken.isNotEmpty(),
                        lastError = null,
                    )
                }
                return true
            }

            stopLocked(clearError = true, emitStopped = false, keepHostActive = true)
            if (preferred == null) {
                _status.update {
                    IduCarBridgeServerStatus(
                        running = false,
                        waitingForNetwork = true,
                        port = port,
                        boundIp = null,
                        boundInterface = null,
                        localIps = emptyList(),
                        pairingOpen = activePin.isNotEmpty(),
                        paired = activeToken.isNotEmpty(),
                        lastError = "Esperando Hotspot o Wi-Fi local (no se expone en datos móviles).",
                    )
                }
                return true
            }

            val socket = try {
                ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(preferred.address, port), 16)
                }
            } catch (error: Exception) {
                Log.w(TAG, "transient bind failure on ${preferred.ip}:$port: ${error.javaClass.simpleName}")
                _status.update {
                    IduCarBridgeServerStatus(
                        running = false,
                        waitingForNetwork = true,
                        port = port,
                        boundIp = null,
                        boundInterface = null,
                        localIps = localBridgeIpv4Addresses(),
                        pairingOpen = activePin.isNotEmpty(),
                        paired = activeToken.isNotEmpty(),
                        lastError = "Esperando interfaz lista (${preferred.ip}:$port)…",
                    )
                }
                return true
            }

            activePort = port
            boundInterface = preferred
            serverSocket = socket
            _status.update {
                IduCarBridgeServerStatus(
                    running = true,
                    waitingForNetwork = false,
                    port = port,
                    boundIp = preferred.ip,
                    boundInterface = preferred.name,
                    localIps = localBridgeIpv4Addresses(),
                    registeredMdns = false,
                    pairingOpen = activePin.isNotEmpty(),
                    paired = activeToken.isNotEmpty(),
                    lastError = null,
                )
            }
            if (!preferred.isTun) {
                registerMdnsLocked(context.applicationContext, port)
            }
            acceptJob = scope.launch { acceptLoop(socket, preferred) }
            Log.i(TAG, "bridge server bound to ${preferred.ip}:$port (${preferred.name}/${preferred.prefixLength})")
            return true
        }
    }

    /** Rebinds automatically if the device switched networks (e.g. home Wi-Fi -> car Hotspot). */
    fun rebindIfNetworkChanged(context: Context) {
        val shouldRebind = synchronized(lifecycleLock) {
            if (!hostActive) return
            val currentSocket = serverSocket
            val preferred = selectBindInterface()
            if (currentSocket == null || currentSocket.isClosed) {
                preferred != null
            } else if (preferred?.ip != boundInterface?.ip) {
                true
            } else {
                _status.update { it.copy(localIps = localBridgeIpv4Addresses()) }
                false
            }
        }
        if (shouldRebind) {
            start(context, activePort, activePin, activeToken)
        }
    }

    /** Updates active PIN/token on a running server without dropping the bound socket. */
    fun updateCredentials(pin: String, token: String) {
        synchronized(lifecycleLock) {
            val validPin = IduCarBridgeProtocol.isValidPinFormat(pin)
            if (validPin && pin != activePin) globalPairFailures.set(0)
            activePin = if (validPin) pin else ""
            activeToken = if (IduCarBridgeProtocol.isValidSessionToken(token)) token else ""
            _status.update {
                it.copy(
                    pairingOpen = activePin.isNotEmpty(),
                    paired = activeToken.isNotEmpty(),
                )
            }
        }
    }

    fun stop() {
        synchronized(lifecycleLock) {
            stopLocked(clearError = true)
        }
    }

    fun refreshLocalIps() {
        _status.update { it.copy(localIps = localBridgeIpv4Addresses()) }
    }

    /** Returns non-cellular local IPv4 addresses suitable for Hotspot, Wi-Fi, or Tailscale. */
    fun localBridgeIpv4Addresses(): List<String> = enumerateEligibleInterfaces().map { it.ip }.distinct()

    private fun selectBindInterface(): BoundInterface? = enumerateEligibleInterfaces().firstOrNull()

    private fun enumerateEligibleInterfaces(): List<BoundInterface> = runCatching {
        val candidates = mutableListOf<Pair<Int, BoundInterface>>()
        val ifaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        while (ifaces.hasMoreElements()) {
            val iface = ifaces.nextElement()
            if (!iface.isUp || iface.isLoopback) continue
            val name = iface.name.orEmpty().lowercase()
            if (CELLULAR_PREFIXES.any { name.startsWith(it) }) continue
            val isTun = name.startsWith("tun") || name.startsWith("tailscale")
            val isHotspot = HOTSPOT_PREFIXES.any { name.startsWith(it) }
            val isWifi = name.startsWith("wlan") || name.startsWith("eth")

            for (ifaceAddr in iface.interfaceAddresses) {
                val addr = ifaceAddr.address
                if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                val ip = addr.hostAddress ?: continue
                if (!IduCarBridgeProtocol.isAllowedBridgeHost(ip, allowTailscaleCgnat = isTun)) continue
                val prefix = ifaceAddr.networkPrefixLength.toInt().coerceIn(8, 32)
                val priority = when {
                    isHotspot -> 0
                    isWifi && ip.startsWith("192.168.") -> 1
                    isWifi -> 2
                    isTun -> 3
                    else -> 4
                }
                candidates += priority to BoundInterface(
                    address = addr,
                    ip = ip,
                    prefixLength = prefix,
                    name = iface.name.orEmpty(),
                    isTun = isTun,
                )
            }
        }
        candidates.sortedBy { it.first }.map { it.second }
    }.getOrDefault(emptyList())

    private fun stopLocked(
        clearError: Boolean,
        errorMessage: String? = null,
        emitStopped: Boolean = true,
        keepHostActive: Boolean = false,
    ) {
        if (!keepHostActive) hostActive = false
        acceptJob?.cancel()
        acceptJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundInterface = null
        val listener = nsdListener
        val mgr = nsdManager
        nsdListener = null
        nsdManager = null
        if (listener != null && mgr != null) {
            runCatching { mgr.unregisterService(listener) }
        }
        synchronized(securityLock) {
            pendingChallenges.clear()
            usedNonces.clear()
            authFailures.clear()
            activeConnectionsPerIp.clear()
        }
        if (emitStopped) {
            _status.update { prev ->
                IduCarBridgeServerStatus(
                    running = false,
                    waitingForNetwork = keepHostActive,
                    port = activePort,
                    boundIp = null,
                    boundInterface = null,
                    localIps = localBridgeIpv4Addresses(),
                    registeredMdns = false,
                    pairingOpen = activePin.isNotEmpty(),
                    paired = activeToken.isNotEmpty(),
                    lastError = if (clearError) errorMessage else (errorMessage ?: prev.lastError),
                )
            }
        }
    }

    private fun registerMdnsLocked(context: Context, port: Int) {
        val mgr = runCatching {
            context.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return
        val info = NsdServiceInfo().apply {
            serviceName = IduCarBridgeProtocol.MDNS_SERVICE_NAME
            serviceType = IduCarBridgeProtocol.MDNS_SERVICE_TYPE
            setPort(port)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                _status.update { it.copy(registeredMdns = true) }
            }

            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "mDNS registration failed code=$errorCode")
                _status.update { it.copy(registeredMdns = false) }
            }

            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                _status.update { it.copy(registeredMdns = false) }
            }

            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        nsdManager = mgr
        nsdListener = listener
        runCatching {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure { error ->
            Log.w(TAG, "mDNS registerService unavailable: ${error.javaClass.simpleName}")
            nsdListener = null
            nsdManager = null
        }
    }

    private suspend fun acceptLoop(socket: ServerSocket, bound: BoundInterface) {
        var exitError: String? = null
        try {
            while (scope.isActive && !socket.isClosed) {
                val client = try {
                    socket.accept()
                } catch (err: SocketException) {
                    if (!socket.isClosed) exitError = "El puente local se detuvo (${err.javaClass.simpleName})."
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (err: Exception) {
                    Log.w(TAG, "accept error: ${err.javaClass.simpleName}")
                    exitError = "Error al aceptar conexión local."
                    break
                }

                val peerIp = client.inetAddress?.hostAddress.orEmpty()
                if (!isPeerAllowed(peerIp, bound)) {
                    runCatching {
                        writeJson(client, 403, "Forbidden", BridgeActionResponse(false, "Solo se permite la subred local."))
                        client.close()
                    }
                    continue
                }
                if (isIpRateLimited(peerIp)) {
                    runCatching {
                        writeJson(client, 429, "Too Many Requests", BridgeActionResponse(false, "Demasiados intentos. Espera un minuto."))
                        client.close()
                    }
                    continue
                }
                if (!acquirePerIpSlot(peerIp)) {
                    runCatching {
                        writeJson(client, 429, "Too Many Requests", BridgeActionResponse(false, "Demasiadas conexiones simultáneas."))
                        client.close()
                    }
                    continue
                }
                if (!clientSlots.tryAcquire()) {
                    releasePerIpSlot(peerIp)
                    runCatching {
                        writeJson(client, 503, "Service Unavailable", BridgeActionResponse(false, "Puente ocupado."))
                        client.close()
                    }
                    continue
                }
                scope.launch {
                    try {
                        handleClient(client, peerIp)
                    } finally {
                        clientSlots.release()
                        releasePerIpSlot(peerIp)
                    }
                }
            }
        } finally {
            synchronized(lifecycleLock) {
                if (serverSocket === socket) {
                    val waiting = hostActive
                    stopLocked(
                        clearError = true,
                        errorMessage = if (waiting) "Red local cambiada; esperando Hotspot o Wi-Fi…" else exitError,
                        keepHostActive = waiting,
                    )
                }
            }
        }
    }

    private fun isPeerAllowed(peerIp: String, bound: BoundInterface): Boolean {
        if (peerIp == "127.0.0.1") return true
        if (bound.isTun) {
            return IduCarBridgeProtocol.isAllowedBridgeHost(peerIp, allowTailscaleCgnat = true)
        }
        return IduCarBridgeProtocol.isSameIpv4Subnet(bound.ip, bound.prefixLength, peerIp)
    }

    private suspend fun handleClient(socket: Socket, peerIp: String) {
        socket.use { conn ->
            conn.soTimeout = READ_WATCHDOG_MS.toInt()
            // Real wall-clock watchdog: forcefully closes a slow-loris socket after 4s total.
            val watchdog = scope.launch {
                delay(READ_WATCHDOG_MS)
                runCatching { conn.close() }
            }
            val parsed = try {
                IduCarBridgeProtocol.readHttpRequest(BufferedInputStream(conn.getInputStream()))
            } catch (_: Exception) {
                if (!conn.isClosed) {
                    writeJson(conn, 408, "Request Timeout", BridgeActionResponse(false, "Tiempo agotado al leer solicitud."))
                }
                return
            } finally {
                watchdog.cancel()
            }

            val req = when (parsed) {
                is BridgeParseResult.Error -> {
                    writeJson(conn, parsed.statusCode, parsed.reason, BridgeActionResponse(false, parsed.message))
                    return
                }
                is BridgeParseResult.Ok -> parsed.request
            }

            when {
                req.method == "GET" && req.path == "/iducar/challenge" -> handleChallenge(conn)
                req.method == "POST" && req.path == "/iducar/pair" -> handlePair(conn, req, peerIp)
                else -> {
                    if (!verifySignedRequest(req, peerIp)) {
                        writeJson(conn, 401, "Unauthorized", BridgeActionResponse(false, "Autenticación rechazada. Re-empareja el puente."))
                        return
                    }
                    routeAuthenticatedRequest(conn, req)
                }
            }
        }
    }

    private fun handleChallenge(conn: Socket) {
        val pin = activePin
        if (!IduCarBridgeProtocol.isValidPinFormat(pin) || globalPairFailures.get() >= MAX_GLOBAL_PAIR_FAILURES) {
            writeJson(
                conn,
                403,
                "Forbidden",
                BridgeActionResponse(false, "Emparejamiento cerrado. Genera un nuevo PIN en tu teléfono."),
            )
            return
        }
        val keyPair = runCatching { IduCarBridgeProtocol.generateEphemeralEcKeyPair() }.getOrNull()
        if (keyPair == null) {
            writeJson(conn, 500, "Internal Server Error", BridgeActionResponse(false, "No se pudo iniciar intercambio seguro."))
            return
        }
        val now = System.currentTimeMillis()
        val nonce = IduCarBridgeProtocol.generateNonce()
        val serverPubB64 = IduCarBridgeProtocol.encodePublicKeyBase64(keyPair)
        synchronized(securityLock) {
            pruneExpiredChallengesLocked(now)
            pendingChallenges[nonce] = PendingChallenge(now, keyPair.private, serverPubB64)
        }
        val payload = IduCarBridgeProtocol.json.encodeToString(
            BridgeChallengeResponse.serializer(),
            BridgeChallengeResponse(
                ok = true,
                nonce = nonce,
                serverPubKey = serverPubB64,
                deviceName = Build.MODEL.orEmpty().ifBlank { "Teléfono IDUPI" },
            ),
        )
        writeRaw(conn, 200, "OK", payload)
    }

    private suspend fun handlePair(conn: Socket, req: ParsedBridgeRequest, peerIp: String) {
        val ctx = appContext
        val pin = activePin
        if (ctx == null || !IduCarBridgeProtocol.isValidPinFormat(pin) ||
            globalPairFailures.get() >= MAX_GLOBAL_PAIR_FAILURES
        ) {
            writeJson(conn, 403, "Forbidden", BridgeActionResponse(false, "Emparejamiento bloqueado o cerrado. Genera un nuevo PIN."))
            return
        }
        val body = runCatching {
            IduCarBridgeProtocol.json.decodeFromString(BridgePairRequest.serializer(), req.body)
        }.getOrNull()
        if (body == null || !IduCarBridgeProtocol.isValidNonce(body.nonce) ||
            body.clientPubKey.isBlank() || body.proof.length != 64
        ) {
            writeJson(conn, 400, "Bad Request", BridgeActionResponse(false, "Solicitud de emparejamiento inválida."))
            return
        }

        val now = System.currentTimeMillis()
        val challenge = synchronized(securityLock) {
            val found = pendingChallenges.remove(body.nonce)
            found?.takeIf { (now - it.issuedAtMs) <= CHALLENGE_TTL_MS }
        }
        if (challenge == null) {
            writeJson(conn, 401, "Unauthorized", BridgeActionResponse(false, "Desafío expirado. Intenta emparejar de nuevo."))
            return
        }

        val expectedProof = IduCarBridgeProtocol.computePairProof(
            pin = pin,
            nonce = body.nonce,
            serverPubKey = challenge.serverPubKeyB64,
            clientPubKey = body.clientPubKey,
        )
        if (!IduCarBridgeProtocol.constantTimeEquals(body.proof, expectedProof)) {
            val failures = globalPairFailures.incrementAndGet()
            recordIpFailure(peerIp)
            if (failures >= MAX_GLOBAL_PAIR_FAILURES) {
                synchronized(lifecycleLock) { activePin = "" }
                runCatching { VehicleGarageProvider.get(ctx).lockHostPairingPin() }
                _status.update {
                    it.copy(
                        pairingOpen = false,
                        lastError = "Emparejamiento bloqueado tras $MAX_GLOBAL_PAIR_FAILURES intentos fallidos. Genera un nuevo PIN.",
                    )
                }
                writeJson(conn, 429, "Too Many Requests", BridgeActionResponse(false, "PIN bloqueado por seguridad. Genera uno nuevo en tu teléfono."))
            } else {
                writeJson(conn, 401, "Unauthorized", BridgeActionResponse(false, "PIN incorrecto."))
            }
            return
        }

        // Derive the 256-bit session token locally via ECDH; the token NEVER crosses the wire.
        val derivedToken = IduCarBridgeProtocol.deriveEcdhSessionToken(
            ownPrivateKey = challenge.serverPrivateKey,
            peerPublicKeyBase64 = body.clientPubKey,
            pin = pin,
            nonce = body.nonce,
            serverPubKeyB64 = challenge.serverPubKeyB64,
            clientPubKeyB64 = body.clientPubKey,
        )
        if (derivedToken == null || !IduCarBridgeProtocol.isValidSessionToken(derivedToken)) {
            writeJson(conn, 400, "Bad Request", BridgeActionResponse(false, "Clave pública del cliente inválida."))
            return
        }

        synchronized(lifecycleLock) {
            activeToken = derivedToken
            activePin = ""
            globalPairFailures.set(0)
        }
        runCatching { VehicleGarageProvider.get(ctx).saveHostPairedToken(derivedToken) }
        _status.update { it.copy(pairingOpen = false, paired = true, lastError = null) }

        val resp = BridgePairResponse(
            ok = true,
            serverVerify = IduCarBridgeProtocol.computePairAck(derivedToken, body.nonce),
            deviceName = Build.MODEL.orEmpty().ifBlank { "Teléfono IDUPI" },
            appVersion = BuildConfig.VERSION_NAME,
            message = "Emparejado correctamente.",
        )
        writeRaw(conn, 200, "OK", IduCarBridgeProtocol.json.encodeToString(BridgePairResponse.serializer(), resp))
    }

    private fun verifySignedRequest(req: ParsedBridgeRequest, peerIp: String): Boolean {
        val token = activeToken
        val ts = req.headers[IduCarBridgeProtocol.HEADER_TIMESTAMP.lowercase()]
        val nonce = req.headers[IduCarBridgeProtocol.HEADER_NONCE.lowercase()]
        val sig = req.headers[IduCarBridgeProtocol.HEADER_SIGNATURE.lowercase()]
        val nowSeconds = System.currentTimeMillis() / 1000L

        val signatureValid = IduCarBridgeProtocol.verifyRequestSignature(
            token = token,
            method = req.method,
            path = req.path,
            timestampHeader = ts,
            nonceHeader = nonce,
            signatureHeader = sig,
            body = req.body,
            nowSeconds = nowSeconds,
        )
        if (!signatureValid || nonce == null) {
            recordIpFailure(peerIp)
            return false
        }

        val nowMs = System.currentTimeMillis()
        val accepted = synchronized(securityLock) {
            pruneExpiredLongMapLocked(usedNonces, nowMs, REPLAY_TTL_MS, MAX_REPLAY_NONCES)
            if (usedNonces.containsKey(nonce)) {
                false
            } else {
                usedNonces[nonce] = nowMs
                authFailures.remove(peerIp)
                true
            }
        }
        if (!accepted) recordIpFailure(peerIp)
        return accepted
    }

    private suspend fun routeAuthenticatedRequest(conn: Socket, req: ParsedBridgeRequest) {
        val ctx = appContext
        if (ctx == null) {
            writeJson(conn, 503, "Service Unavailable", BridgeActionResponse(false, "Bridge no inicializado."))
            return
        }
        try {
            when {
                req.method == "GET" && req.path == "/iducar/ping" -> {
                    val partition = currentDrivingPartition()
                    val payload = IduCarBridgeProtocol.json.encodeToString(
                        BridgePingResponse.serializer(),
                        BridgePingResponse(
                            ok = true,
                            deviceName = Build.MODEL.orEmpty().ifBlank { "Teléfono IDUPI" },
                            appVersion = BuildConfig.VERSION_NAME,
                            openAlertsCount = partition.groups.size,
                        ),
                    )
                    writeRaw(conn, 200, "OK", payload)
                }

                req.method == "GET" && req.path == "/iducar/alerts" -> {
                    val notices = InboxLocalNoticesProvider.getOrNull()?.load()
                    val partition = currentDrivingPartition(notices?.items.orEmpty())
                    val dtos = partition.groups.map { group ->
                        IduCarBridgeProtocol.mapGroupToDto(
                            group = group,
                            canReply = ReplyActionRegistry.has(group.conversationKey),
                        )
                    }
                    val payload = IduCarBridgeProtocol.json.encodeToString(
                        BridgeAlertsResponse.serializer(),
                        BridgeAlertsResponse(
                            revision = notices?.revision ?: 0L,
                            filteredNoiseCount = partition.filteredNoiseCount,
                            groups = dtos,
                        ),
                    )
                    writeRaw(conn, 200, "OK", payload)
                }

                req.method == "GET" && req.path == "/iducar/briefing" -> {
                    val notices = InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty()
                    val script = CarAssistantCoordinator.synthesizeAlertsBriefing(notices, silencedSet())
                    writeJson(conn, 200, "OK", BridgeActionResponse(ok = true, message = script))
                }

                req.method == "POST" && req.path == "/iducar/reply" -> {
                    val body = runCatching {
                        IduCarBridgeProtocol.json.decodeFromString(BridgeReplyRequest.serializer(), req.body)
                    }.getOrNull()
                    if (body == null || body.conversationKey.isBlank() || body.replyText.isBlank()) {
                        writeJson(conn, 400, "Bad Request", BridgeActionResponse(false, "Solicitud de respuesta inválida."))
                        return
                    }
                    val outcome = CarAssistantCoordinator.replyToAlert(
                        context = ctx,
                        conversationKey = body.conversationKey,
                        replyText = body.replyText,
                    )
                    if (outcome.sent && body.itemIds.isNotEmpty()) {
                        dismissExactIds(body.itemIds.toSet())
                    }
                    writeJson(conn, 200, "OK", BridgeActionResponse(outcome.sent, outcome.message))
                }

                req.method == "POST" && req.path == "/iducar/dismiss" -> {
                    val body = runCatching {
                        IduCarBridgeProtocol.json.decodeFromString(BridgeDismissRequest.serializer(), req.body)
                    }.getOrNull()
                    if (body == null) {
                        writeJson(conn, 400, "Bad Request", BridgeActionResponse(false, "Solicitud de descarte inválida."))
                        return
                    }
                    if (body.itemIds.isNotEmpty()) {
                        dismissExactIds(body.itemIds.toSet())
                    }
                    writeJson(conn, 200, "OK", BridgeActionResponse(true, "Alertas actualizadas."))
                }

                req.method == "POST" && req.path == "/iducar/ask" -> {
                    val body = runCatching {
                        IduCarBridgeProtocol.json.decodeFromString(BridgeAskRequest.serializer(), req.body)
                    }.getOrNull()
                    val prompt = body?.prompt?.trim().orEmpty()
                    if (prompt.isEmpty()) {
                        writeJson(conn, 400, "Bad Request", BridgeActionResponse(false, "Consulta vacía."))
                        return
                    }
                    val answer = CarAssistantCoordinator.handlePrompt(ctx, prompt, fromRemoteBridge = true)
                    writeJson(conn, 200, "OK", BridgeActionResponse(true, answer))
                }

                else -> writeJson(conn, 404, "Not Found", BridgeActionResponse(false, "Ruta no encontrada."))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "route ${req.path} failed: ${error.javaClass.simpleName}")
            writeJson(conn, 500, "Internal Server Error", BridgeActionResponse(false, "Error interno del puente."))
        }
    }

    private suspend fun dismissExactIds(targetIds: Set<String>) {
        val provider = InboxLocalNoticesProvider.getOrNull() ?: return
        val matching = provider.load().items.filter { it.id in targetIds }
        if (matching.isNotEmpty()) provider.dismiss(matching)
    }

    private suspend fun currentDrivingPartition(
        items: List<com.idupi.app.domain.model.InboxItem>? = null,
    ) = CarAudioPolicy.partitionDrivingAlerts(
        items = items ?: InboxLocalNoticesProvider.getOrNull()?.load()?.items.orEmpty(),
        silencedConversations = silencedSet(),
    )

    private suspend fun silencedSet(): Set<String> = runCatching {
        SettingsProvider.repository.inboxSettings.first().silencedConversations
    }.getOrDefault(emptySet())

    private fun acquirePerIpSlot(peerIp: String): Boolean = synchronized(securityLock) {
        val count = activeConnectionsPerIp[peerIp] ?: 0
        if (count >= MAX_CONCURRENT_PER_IP) return false
        activeConnectionsPerIp[peerIp] = count + 1
        true
    }

    private fun releasePerIpSlot(peerIp: String) = synchronized(securityLock) {
        val next = (activeConnectionsPerIp[peerIp] ?: 1) - 1
        if (next <= 0) activeConnectionsPerIp.remove(peerIp) else activeConnectionsPerIp[peerIp] = next
    }

    private fun isIpRateLimited(peerIp: String): Boolean = synchronized(securityLock) {
        val now = System.currentTimeMillis()
        val window = authFailures[peerIp] ?: return false
        if (now - window.windowStartMs > AUTH_WINDOW_MS) {
            authFailures.remove(peerIp)
            return false
        }
        window.count >= MAX_AUTH_FAILURES_PER_IP
    }

    private fun recordIpFailure(peerIp: String) = synchronized(securityLock) {
        val now = System.currentTimeMillis()
        val existing = authFailures[peerIp]
        val next = if (existing == null || now - existing.windowStartMs > AUTH_WINDOW_MS) {
            FailureWindow(now, 1)
        } else {
            existing.copy(count = existing.count + 1)
        }
        authFailures[peerIp] = next
        while (authFailures.size > MAX_FAILURE_ENTRIES) {
            val oldestKey = authFailures.keys.firstOrNull() ?: break
            authFailures.remove(oldestKey)
        }
    }

    private fun pruneExpiredChallengesLocked(nowMs: Long) {
        val iter = pendingChallenges.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMs - entry.value.issuedAtMs > CHALLENGE_TTL_MS) iter.remove()
        }
        while (pendingChallenges.size >= MAX_CHALLENGES) {
            val oldest = pendingChallenges.keys.firstOrNull() ?: break
            pendingChallenges.remove(oldest)
        }
    }

    private fun pruneExpiredLongMapLocked(
        map: LinkedHashMap<String, Long>,
        nowMs: Long,
        ttlMs: Long,
        maxSize: Int,
    ) {
        val iter = map.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (nowMs - entry.value > ttlMs) iter.remove()
        }
        while (map.size >= maxSize) {
            val oldest = map.keys.firstOrNull() ?: break
            map.remove(oldest)
        }
    }

    private fun writeJson(conn: Socket, statusCode: Int, reason: String, body: BridgeActionResponse) {
        val json = IduCarBridgeProtocol.json.encodeToString(BridgeActionResponse.serializer(), body)
        writeRaw(conn, statusCode, reason, json)
    }

    private fun writeRaw(conn: Socket, statusCode: Int, reason: String, jsonBody: String) {
        runCatching {
            val out = conn.getOutputStream()
            out.write(IduCarBridgeProtocol.formatHttpResponse(statusCode, reason, jsonBody))
            out.flush()
        }
    }
}
