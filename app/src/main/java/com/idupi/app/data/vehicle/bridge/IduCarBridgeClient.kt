package com.idupi.app.data.vehicle.bridge

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

/** One discovered phone host on local Wi-Fi / Hotspot via `_iducar._tcp.` mDNS. */
data class DiscoveredBridgeHost(
    val hostIp: String,
    val port: Int,
    val serviceName: String,
)

/** Local outcome of ECDH pairing containing the locally derived 256-bit token. */
data class PairedBridgeSession(
    val token: String,
    val deviceName: String,
    val appVersion: String,
)

/** Typed result wrapper for bridge calls so cockpit UI shows clean status messages. */
sealed interface BridgeCallResult<out T> {
    data class Ok<T>(val data: T) : BridgeCallResult<T>
    data class Error(val message: String, val authFailed: Boolean = false) : BridgeCallResult<Nothing>
}

/**
 * Hardened local-only HTTP + mDNS client used on an AI Box / Android car screen
 * (`CAR_CLIENT`) to pair via ephemeral ECDH + PIN-bound HMAC and sync server
 * clock offset automatically for head units without an RTC battery.
 */
object IduCarBridgeClient {

    private const val TAG = "IduCarBridgeClient"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    /** Learned `(serverEpoch - localEpoch)` offset in seconds for head units with drifted clocks. */
    @Volatile
    private var clockOffsetSeconds: Long = 0L

    private val fastClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .callTimeout(10, TimeUnit.SECONDS)
            .build()
    }

    /** Slightly longer read budget for remote AI prompt/briefing synthesis on the phone. */
    private val aiClient: OkHttpClient by lazy {
        fastClient.newBuilder()
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(24, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Executes two-step ephemeral ECDH (`secp256r1`) + PIN-bound HMAC pairing:
     * neither the PIN nor the derived 256-bit session token crosses the wire.
     */
    suspend fun pair(hostIp: String, port: Int, pin: String): BridgeCallResult<PairedBridgeSession> =
        withContext(Dispatchers.IO) {
            if (!IduCarBridgeProtocol.isAllowedBridgeHost(hostIp, allowTailscaleCgnat = true)) {
                return@withContext BridgeCallResult.Error("Solo se permiten direcciones IP locales privadas.")
            }
            if (!IduCarBridgeProtocol.isValidPort(port)) {
                return@withContext BridgeCallResult.Error("Puerto inválido ($port).")
            }
            val cleanPin = pin.trim()
            if (!IduCarBridgeProtocol.isValidPinFormat(cleanPin)) {
                return@withContext BridgeCallResult.Error("Ingresa el PIN de 6 dígitos del teléfono.")
            }

            val challengeReq = Request.Builder()
                .url("http://${hostIp.trim()}:$port/iducar/challenge")
                .get()
                .build()
            val challengeRes = runCall(fastClient, challengeReq) { body ->
                IduCarBridgeProtocol.json.decodeFromString(BridgeChallengeResponse.serializer(), body)
            }
            val challenge = when (challengeRes) {
                is BridgeCallResult.Ok -> challengeRes.data
                is BridgeCallResult.Error -> return@withContext challengeRes
            }
            if (!IduCarBridgeProtocol.isValidNonce(challenge.nonce) || challenge.serverPubKey.isBlank()) {
                return@withContext BridgeCallResult.Error("Desafío inválido del teléfono.")
            }

            val clientKeyPair = runCatching { IduCarBridgeProtocol.generateEphemeralEcKeyPair() }.getOrNull()
                ?: return@withContext BridgeCallResult.Error("No se pudo generar clave local segura.")
            val clientPubB64 = IduCarBridgeProtocol.encodePublicKeyBase64(clientKeyPair)
            val derivedToken = IduCarBridgeProtocol.deriveEcdhSessionToken(
                ownPrivateKey = clientKeyPair.private,
                peerPublicKeyBase64 = challenge.serverPubKey,
                pin = cleanPin,
                nonce = challenge.nonce,
                serverPubKeyB64 = challenge.serverPubKey,
                clientPubKeyB64 = clientPubB64,
            ) ?: return@withContext BridgeCallResult.Error("Clave pública del teléfono inválida.")

            val proof = IduCarBridgeProtocol.computePairProof(
                pin = cleanPin,
                nonce = challenge.nonce,
                serverPubKey = challenge.serverPubKey,
                clientPubKey = clientPubB64,
            )
            val pairPayload = IduCarBridgeProtocol.json.encodeToString(
                BridgePairRequest.serializer(),
                BridgePairRequest(
                    nonce = challenge.nonce,
                    clientPubKey = clientPubB64,
                    proof = proof,
                    clientName = Build.MODEL.orEmpty().ifBlank { "IDUCar" },
                ),
            )
            val pairReq = Request.Builder()
                .url("http://${hostIp.trim()}:$port/iducar/pair")
                .post(pairPayload.toRequestBody(JSON_MEDIA))
                .build()
            val pairRes = runCall(fastClient, pairReq) { body ->
                IduCarBridgeProtocol.json.decodeFromString(BridgePairResponse.serializer(), body)
            }
            when (pairRes) {
                is BridgeCallResult.Error -> pairRes
                is BridgeCallResult.Ok -> {
                    val resp = pairRes.data
                    val expectedAck = IduCarBridgeProtocol.computePairAck(derivedToken, challenge.nonce)
                    if (!resp.ok || !IduCarBridgeProtocol.constantTimeEquals(resp.serverVerify, expectedAck)) {
                        BridgeCallResult.Error("No se pudo verificar la identidad del teléfono.", authFailed = true)
                    } else {
                        BridgeCallResult.Ok(
                            PairedBridgeSession(
                                token = derivedToken,
                                deviceName = resp.deviceName.ifBlank { challenge.deviceName },
                                appVersion = resp.appVersion,
                            )
                        )
                    }
                }
            }
        }

    suspend fun ping(hostIp: String, port: Int, token: String): BridgeCallResult<BridgePingResponse> =
        executeSignedGet(fastClient, hostIp, port, token, "/iducar/ping") { body ->
            IduCarBridgeProtocol.json.decodeFromString(BridgePingResponse.serializer(), body)
        }

    suspend fun fetchAlerts(hostIp: String, port: Int, token: String): BridgeCallResult<BridgeAlertsResponse> =
        executeSignedGet(fastClient, hostIp, port, token, "/iducar/alerts") { body ->
            IduCarBridgeProtocol.json.decodeFromString(BridgeAlertsResponse.serializer(), body)
        }

    suspend fun fetchBriefing(hostIp: String, port: Int, token: String): BridgeCallResult<BridgeActionResponse> =
        executeSignedGet(aiClient, hostIp, port, token, "/iducar/briefing") { body ->
            IduCarBridgeProtocol.json.decodeFromString(BridgeActionResponse.serializer(), body)
        }

    suspend fun sendReply(
        hostIp: String,
        port: Int,
        token: String,
        conversationKey: String,
        replyText: String,
        itemIds: List<String>,
    ): BridgeCallResult<BridgeActionResponse> {
        val payload = IduCarBridgeProtocol.json.encodeToString(
            BridgeReplyRequest.serializer(),
            BridgeReplyRequest(
                conversationKey = conversationKey,
                replyText = replyText,
                itemIds = itemIds,
            ),
        )
        return executeSignedPost(fastClient, hostIp, port, token, "/iducar/reply", payload)
    }

    suspend fun dismiss(
        hostIp: String,
        port: Int,
        token: String,
        itemIds: List<String>,
        conversationKey: String? = null,
    ): BridgeCallResult<BridgeActionResponse> {
        val payload = IduCarBridgeProtocol.json.encodeToString(
            BridgeDismissRequest.serializer(),
            BridgeDismissRequest(itemIds = itemIds, conversationKey = conversationKey),
        )
        return executeSignedPost(fastClient, hostIp, port, token, "/iducar/dismiss", payload)
    }

    suspend fun askAssistant(
        hostIp: String,
        port: Int,
        token: String,
        prompt: String,
    ): BridgeCallResult<BridgeActionResponse> {
        val payload = IduCarBridgeProtocol.json.encodeToString(
            BridgeAskRequest.serializer(),
            BridgeAskRequest(prompt = prompt),
        )
        return executeSignedPost(aiClient, hostIp, port, token, "/iducar/ask", payload)
    }

    /** Discovers the first local `_iducar._tcp.` phone host via NsdManager (owner confirms before pairing). */
    @Suppress("DEPRECATION")
    suspend fun discoverPhoneHost(
        context: Context,
        timeoutMs: Long = 4_000L,
    ): DiscoveredBridgeHost? = withContext(Dispatchers.IO) {
        val nsd = runCatching {
            context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
        }.getOrNull() ?: return@withContext null

        val found = CompletableDeferred<DiscoveredBridgeHost?>()
        val resolving = AtomicBoolean(false)

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(regType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onServiceLost(service: NsdServiceInfo) = Unit

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                found.complete(null)
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (found.isCompleted) return
                if (!resolving.compareAndSet(false, true)) return
                val resolveListener = object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                        resolving.set(false)
                    }

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val ip = info.host?.hostAddress.orEmpty()
                        val port = info.port
                        if (IduCarBridgeProtocol.isAllowedBridgeHost(ip, allowTailscaleCgnat = false) &&
                            IduCarBridgeProtocol.isValidPort(port)
                        ) {
                            found.complete(
                                DiscoveredBridgeHost(
                                    hostIp = ip,
                                    port = port,
                                    serviceName = info.serviceName.orEmpty(),
                                )
                            )
                        } else {
                            resolving.set(false)
                        }
                    }
                }
                runCatching { nsd.resolveService(serviceInfo, resolveListener) }
                    .onFailure { resolving.set(false) }
            }
        }

        val started = runCatching {
            nsd.discoverServices(
                IduCarBridgeProtocol.MDNS_SERVICE_TYPE,
                NsdManager.PROTOCOL_DNS_SD,
                discoveryListener,
            )
            true
        }.onFailure { error ->
            Log.w(TAG, "mDNS discovery unavailable: ${error.javaClass.simpleName}")
        }.getOrDefault(false)

        if (!started) return@withContext null
        try {
            withTimeoutOrNull(timeoutMs) { found.await() }
        } finally {
            runCatching { nsd.stopServiceDiscovery(discoveryListener) }
        }
    }

    private suspend fun <T> executeSignedGet(
        client: OkHttpClient,
        hostIp: String,
        port: Int,
        token: String,
        path: String,
        decode: (String) -> T,
    ): BridgeCallResult<T> = withContext(Dispatchers.IO) {
        validateSignedTarget(hostIp, port, token)?.let { return@withContext it }
        executeWithClockRetry(client, decode) {
            signedRequestBuilder(hostIp, port, token, "GET", path, "").get().build()
        }
    }

    private suspend fun executeSignedPost(
        client: OkHttpClient,
        hostIp: String,
        port: Int,
        token: String,
        path: String,
        jsonBody: String,
    ): BridgeCallResult<BridgeActionResponse> = withContext(Dispatchers.IO) {
        validateSignedTarget(hostIp, port, token)?.let { return@withContext it }
        executeWithClockRetry(client, { body ->
            IduCarBridgeProtocol.json.decodeFromString(BridgeActionResponse.serializer(), body)
        }) {
            signedRequestBuilder(hostIp, port, token, "POST", path, jsonBody)
                .post(jsonBody.toRequestBody(JSON_MEDIA))
                .build()
        }
    }

    /** Retries once if a 401 came from a drifted head-unit clock corrected by `X-IduCar-Server-Time`. */
    private suspend fun <T> executeWithClockRetry(
        client: OkHttpClient,
        decode: (String) -> T,
        buildRequest: () -> Request,
    ): BridgeCallResult<T> {
        val offsetBefore = clockOffsetSeconds
        val first = runCall(client, buildRequest(), decode)
        if (first is BridgeCallResult.Error && first.authFailed &&
            kotlin.math.abs(clockOffsetSeconds - offsetBefore) >= 15L
        ) {
            return runCall(client, buildRequest(), decode)
        }
        return first
    }

    private fun signedRequestBuilder(
        hostIp: String,
        port: Int,
        token: String,
        method: String,
        path: String,
        body: String,
    ): Request.Builder {
        val ts = (System.currentTimeMillis() / 1000L) + clockOffsetSeconds
        val nonce = IduCarBridgeProtocol.generateNonce()
        val sig = IduCarBridgeProtocol.computeRequestSignature(token.trim(), method, path, ts, nonce, body)
        return Request.Builder()
            .url("http://${hostIp.trim()}:$port$path")
            .header(IduCarBridgeProtocol.HEADER_TIMESTAMP, ts.toString())
            .header(IduCarBridgeProtocol.HEADER_NONCE, nonce)
            .header(IduCarBridgeProtocol.HEADER_SIGNATURE, sig)
    }

    private fun validateSignedTarget(hostIp: String, port: Int, token: String): BridgeCallResult.Error? {
        if (!IduCarBridgeProtocol.isAllowedBridgeHost(hostIp, allowTailscaleCgnat = true)) {
            return BridgeCallResult.Error("Solo se permiten direcciones IP locales privadas.")
        }
        if (!IduCarBridgeProtocol.isValidPort(port)) {
            return BridgeCallResult.Error("Puerto inválido ($port).")
        }
        if (!IduCarBridgeProtocol.isValidSessionToken(token.trim())) {
            return BridgeCallResult.Error("Empareja primero este equipo con el PIN de tu teléfono.", authFailed = true)
        }
        return null
    }

    /** Cancellable OkHttp execution with strict response-body cap and server-time clock sync. */
    private suspend fun <T> runCall(
        client: OkHttpClient,
        request: Request,
        decode: (String) -> T,
    ): BridgeCallResult<T> = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!cont.isActive) return
                Log.d(TAG, "bridge call failed: ${e.javaClass.simpleName}")
                cont.resume(BridgeCallResult.Error("No se pudo conectar al teléfono en red local."))
            }

            override fun onResponse(call: Call, response: Response) {
                if (!cont.isActive) {
                    response.close()
                    return
                }
                val result = response.use { resp ->
                    resp.header(IduCarBridgeProtocol.HEADER_SERVER_TIME)?.toLongOrNull()?.let { serverEpoch ->
                        val localEpoch = System.currentTimeMillis() / 1000L
                        clockOffsetSeconds = serverEpoch - localEpoch
                    }
                    val raw = readBoundedBody(resp)
                        ?: return@use BridgeCallResult.Error("Respuesta demasiado grande del teléfono.")
                    when {
                        resp.code == 401 -> BridgeCallResult.Error(
                            extractErrorMessage(raw, "Autenticación rechazada. Re-empareja el puente."),
                            authFailed = true,
                        )
                        resp.code == 429 -> BridgeCallResult.Error(
                            extractErrorMessage(raw, "Demasiados intentos. Genera un nuevo PIN en tu teléfono."),
                            authFailed = true,
                        )
                        !resp.isSuccessful -> BridgeCallResult.Error(
                            extractErrorMessage(raw, "Error del puente (${resp.code}).")
                        )
                        else -> runCatching { BridgeCallResult.Ok(decode(raw)) }
                            .getOrElse { BridgeCallResult.Error("Respuesta inválida del puente.") }
                    }
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }

    private fun readBoundedBody(response: Response): String? {
        val stream = response.body?.byteStream() ?: return ""
        val out = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read == -1) break
            total += read
            if (total > IduCarBridgeProtocol.MAX_RESPONSE_BYTES) return null
            out.write(buf, 0, read)
        }
        return out.toByteArray().decodeToString()
    }

    private fun extractErrorMessage(raw: String, fallback: String): String =
        runCatching {
            IduCarBridgeProtocol.json.decodeFromString(BridgeActionResponse.serializer(), raw).message
        }.getOrNull().orEmpty().ifBlank { fallback }
}
