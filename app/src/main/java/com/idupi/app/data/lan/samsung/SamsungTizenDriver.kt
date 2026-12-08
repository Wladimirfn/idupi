package com.idupi.app.data.lan.samsung

import android.content.Context
import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanPowerOn
import com.idupi.app.data.lan.LanSecretStore
import com.idupi.app.data.lan.PowerOnPlan
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * Samsung Tizen TV driver (lan-devices T3): wss on 8002 with the stored token,
 * the TV's own allow prompt on the first connection, key clicks and app launch.
 * Public protocol, marked untested-live until a real unit proves it.
 */
class SamsungTizenDriver(
    context: Context,
    private val powerOn: LanPowerOn = LanPowerOn(context),
) : LanDriver {

    override val id: String = SamsungProtocol.DRIVER_ID
    override val untestedLive: Boolean = true

    override val actions: List<LanAction> = listOf(
        LanAction.PowerOff,
        LanAction.PowerOn,
        LanAction.VolumeUp(),
        LanAction.VolumeDown(),
        LanAction.VolumeGet,
        LanAction.MuteOn,
        LanAction.MuteOff,
        LanAction.Home,
        LanAction.Back,
        LanAction.Up,
        LanAction.Down,
        LanAction.Left,
        LanAction.Right,
        LanAction.Ok,
        LanAction.Play,
        LanAction.Pause,
        LanAction.Info,
        LanAction.TvSearch,
        LanAction.Launch(""),
    )

    private val tokens = LanSecretStore(context, "samsung-tokens.json")

    private val client: OkHttpClient = run {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                Unit

            override fun checkServerTrusted(
                chain: Array<out X509Certificate>?,
                authType: String?,
            ) = Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trust), SecureRandom())
        }
        OkHttpClient.Builder()
            .sslSocketFactory(sslContext.socketFactory, trust)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        if (SamsungProtocol.PORT in device.ports) return true
        val samsung = device.manufacturer?.contains("samsung", ignoreCase = true) == true
        val tv = device.kind == LanKind.TV || device.model?.contains("tv", ignoreCase = true) == true
        if (samsung && tv) return true
        return device.services.any {
            it.contains("samsung", ignoreCase = true) || it.contains("tizen", ignoreCase = true)
        }
    }

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (pin != null) return@withContext fail("Esta TV no usa PIN.")
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección de la TV no es de la red local.")
            }
            if (tokens.get(device.id) != null) {
                return@withContext LanDriverResult(true, "Ya está vinculada «${device.name}».")
            }
            val connected = connect(device, token = null, timeoutMs = PAIR_TIMEOUT_MS)
                ?: return@withContext fail(
                    "La TV no respondió. Acepta el aviso en su pantalla y vuelve a intentar."
                )
            val token = connected.token
            connected.socket.close(1000, null)
            if (token.isNullOrBlank()) {
                return@withContext fail("La TV no devolvió un token de vinculación.")
            }
            tokens.put(device.id, token)
            Log.i(TAG, "paired pkg=${device.id}")
            LanDriverResult(true, "Vinculada «${device.name}».", mac = device.mac)
        }

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (!LanAddresses.isPrivateIpv4(device.ip)) {
                return@withContext fail("La dirección de la TV no es de la red local.")
            }
            if (action == LanAction.PowerOn) {
                return@withContext powerOn.powerOn(
                    name = device.name,
                    mac = device.mac,
                    ip = device.ip,
                    ports = PowerOnPlan.probePorts(device),
                    hint = PowerOnPlan.hint(id),
                )
            }
            if (action == LanAction.Info) {
                return@withContext LanDriverResult(true, "TV Samsung «${device.name}».")
            }
            if (action == LanAction.VolumeGet) {
                return@withContext fail("No puedo leer el volumen en esta TV.")
            }
            val volumeSteps = when (action) {
                is LanAction.VolumeUp -> action.steps.coerceIn(1, 50)
                is LanAction.VolumeDown -> action.steps.coerceIn(1, 50)
                else -> 0
            }
            if (volumeSteps > 0) {
                val up = action is LanAction.VolumeUp
                val token = tokens.get(device.id) ?: return@withContext fail("Vincula la TV primero.")
                val connected = connect(device, token, CONNECT_TIMEOUT_MS)
                    ?: return@withContext fail("La TV no aceptó la conexión. Vuelve a vincularla.")
                val key = if (up) "KEY_VOLUP" else "KEY_VOLDOWN"
                repeat(volumeSteps) {
                    connected.socket.send(SamsungProtocol.keyMessage(key))
                    delay(VOLUME_STEP_MS)
                }
                connected.socket.close(1000, null)
                val text = if (volumeSteps == 1) {
                    if (up) "Subiendo el volumen." else "Bajando el volumen."
                } else {
                    (if (up) "Subiendo" else "Bajando") + " $volumeSteps pasos."
                }
                return@withContext LanDriverResult(true, text)
            }
            val message = when (action) {
                is LanAction.Launch -> {
                    val appId = SamsungProtocol.appIdFor(action.query)
                        ?: return@withContext fail(
                            "No conozco esa app. Puedo abrir: " +
                                SamsungProtocol.supportedNames.joinToString(", ") + "."
                        )
                    SamsungProtocol.launchMessage(appId)
                }
                else -> {
                    val key = SamsungProtocol.KEYS[action]
                        ?: return@withContext fail("Ese control no existe en esta TV.")
                    SamsungProtocol.keyMessage(key)
                }
            }
            val token = tokens.get(device.id) ?: return@withContext fail("Vincula la TV primero.")
            val connected = connect(device, token, CONNECT_TIMEOUT_MS)
                ?: return@withContext fail("La TV no aceptó la conexión. Vuelve a vincularla.")
            connected.socket.send(message)
            connected.socket.close(1000, null)
            LanDriverResult(true, textFor(action))
        }

    private data class Connected(val socket: WebSocket, val token: String?)

    private suspend fun connect(
        device: LanDevice,
        token: String?,
        timeoutMs: Long,
    ): Connected? {
        val connected = CompletableDeferred<Connected?>()
        val socket = client.newWebSocket(
            Request.Builder().url(SamsungProtocol.websocketUrl(device.ip, token)).build(),
            object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (SamsungProtocol.isConnectEvent(text)) {
                        connected.complete(Connected(webSocket, SamsungProtocol.parseConnectToken(text)))
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!connected.isCompleted) connected.complete(null)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!connected.isCompleted) connected.complete(null)
                }
            },
        )
        val result = withTimeoutOrNull(timeoutMs) { connected.await() }
        if (result == null) socket.close(1000, null)
        return result
    }

    private fun textFor(action: LanAction): String = when (action) {
        LanAction.PowerOff -> "Apagando la TV."
        is LanAction.VolumeUp -> "Subiendo el volumen."
        is LanAction.VolumeDown -> "Bajando el volumen."
        LanAction.MuteOn, LanAction.MuteOff -> "Silencio alternado."
        LanAction.Home -> "Inicio."
        LanAction.Back -> "Atrás."
        LanAction.TvSearch -> "Abriendo la búsqueda de la TV."
        is LanAction.Launch -> "Abriendo «${action.query}»."
        else -> "Tecla enviada."
    }

    private fun fail(text: String) = LanDriverResult(false, text)

    private companion object {
        const val TAG = "IdupiLan"
        const val TIMEOUT_MS = 5_000L
        const val CONNECT_TIMEOUT_MS = 5_000L
        const val PAIR_TIMEOUT_MS = 60_000L
        const val VOLUME_STEP_MS = 120L
    }
}
