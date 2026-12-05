package com.idupi.app.data.lan.lg

import android.content.Context
import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanAddresses
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanKind
import com.idupi.app.data.lan.LanPowerOn
import com.idupi.app.data.lan.PowerOnPlan
import com.idupi.app.data.lan.care.LgCarePayloads
import com.idupi.app.data.lan.care.LgCareWrite
import com.idupi.app.data.lan.care.LgUpdateInfo
import java.io.IOException
import java.net.URI
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/**
 * LG webOS TV driver over SSAP (lan-devices T1).
 *
 * A command opens one short-lived WebSocket, registers with the stored
 * client-key and waits for the TV's response. The first pairing registers with
 * `pairingType: PROMPT`, which makes the TV show its own accept dialog; the
 * returned client-key is stored in [LgCredentialsStore]. Keys go through the
 * TV's pointer-input socket, and power-on uses Wake-on-LAN with the MAC the TV
 * or its mDNS record revealed.
 *
 * TLS: webOS uses a self-signed certificate on `wss://<lan-ip>:3001`. Only this
 * driver builds a trust-all client, only for a private IPv4 address, and only
 * for the fallback `wss` attempt; `ws://<lan-ip>:3000` uses the normal client.
 * Nothing is persisted about the certificate.
 */
class LgWebOsDriver(
    context: Context,
    private val credentials: LgCredentialsStore = LgCredentialsStore(context),
    private val powerOn: LanPowerOn = LanPowerOn(context),
) : LanDriver {

    override val id: String = LgProtocol.DRIVER_ID

    override val actions: List<LanAction> = listOf(
        LanAction.PowerOff,
        LanAction.PowerOn,
        LanAction.VolumeUp(),
        LanAction.VolumeDown(),
        LanAction.VolumeGet,
        LanAction.VolumeSet(0),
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
        LanAction.Menu,
        LanAction.Info,
        LanAction.TvSearch,
        LanAction.SendText(""),
        LanAction.Launch(""),
        LanAction.OpenUrl(""),
        LanAction.Input(""),
    )

    private val json = Json

    private val normalClient = OkHttpClient.Builder()
        .connectTimeout(LgProtocol.REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    /** Trust-all is scoped to the TV's LAN certificate, never to the internet. */
    private val lanTrustAllClient: OkHttpClient by lazy {
        val trust = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                Unit

            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                Unit

            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val context = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(trust), SecureRandom())
        }
        OkHttpClient.Builder()
            .sslSocketFactory(context.socketFactory, trust)
            .hostnameVerifier { _, _ -> true }
            .connectTimeout(LgProtocol.REQUEST_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
    }

    override fun matches(device: LanDevice): Boolean {
        if (device.ip.isBlank()) return false
        val md = device.txt["md"]?.equals("WEBOS", ignoreCase = true) == true
        val text = listOfNotNull(device.name, device.model, device.manufacturer)
            .joinToString(" ")
        return md ||
            text.contains("webos", ignoreCase = true) ||
            (device.kind == LanKind.TV &&
                device.manufacturer?.contains("LG", ignoreCase = true) == true)
    }

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (pin != null) return@withContext fail("Esta TV no usa PIN.")
            if (!LanAddresses.isPrivateIpv4(device.ip)) return@withContext fail(NOT_LOCAL)
            if (credentials.get(device.id)?.clientKey != null) {
                return@withContext LanDriverResult(true, "Ya está vinculada «${device.name}».")
            }
            val opened = open(device, clientKey = null, timeoutMs = LgProtocol.PAIR_TIMEOUT_MS)
            val session = opened.session ?: return@withContext fail(
                opened.error
                    ?: "La TV no respondió. Acepta el aviso en su pantalla y vuelve a intentar."
            )
            try {
                val clientKey = LgProtocol.clientKeyOf(session.registered)
                    ?: return@withContext fail("La TV no devolvió una clave de vinculación.")
                val mac = device.mac ?: discoverMac(session)?.also { found ->
                    Log.i(TAG, "mac pkg=${device.id} found=${found.isNotBlank()}")
                }
                credentials.save(device.id, clientKey, mac)
                // The Design lists createToast; use it once as a visible confirmation.
                request(
                    session,
                    "req_toast",
                    "ssap://system.notifications/createToast",
                    LgProtocol.toastPayload("IDUPI conectado"),
                )
                LanDriverResult(true, "Vinculada «${device.name}».", mac = mac)
            } finally {
                session.close()
            }
        }

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult {
        if (!LanAddresses.isPrivateIpv4(device.ip)) return fail(NOT_LOCAL)
        if (action == LanAction.PowerOn) {
            return withContext(Dispatchers.IO) {
                val mac = credentials.get(device.id)?.mac ?: device.mac
                powerOn.powerOn(
                    name = device.name,
                    mac = mac,
                    ip = device.ip,
                    ports = PowerOnPlan.probePorts(device),
                    hint = PowerOnPlan.hint(id),
                )
            }
        }
        val stored = credentials.get(device.id)
        val clientKey = stored?.clientKey ?: return fail("Vincula la TV primero.")
        return withContext(Dispatchers.IO) {
            val opened = open(
                device,
                clientKey = clientKey,
                timeoutMs = LgProtocol.REQUEST_TIMEOUT_MS,
            )
            val session = opened.session
                ?: return@withContext fail(
                    opened.error ?: "La TV no aceptó la vinculación. Vuelve a vincularla."
                )
            try {
                when (action) {
                    LanAction.PowerOff -> requestOk(
                        session,
                        "ssap://system/turnOff",
                        name = "Apagando «${device.name}».",
                    )
                    is LanAction.VolumeUp -> volumeSteps(session, up = true, action.steps)
                    is LanAction.VolumeDown -> volumeSteps(session, up = false, action.steps)
                    is LanAction.VolumeSet -> {
                        val written = requestOk(
                            session,
                            "ssap://audio/setVolume",
                            LgProtocol.setVolumePayload(action.value),
                            name = "Volumen en ${action.value}.",
                        )
                        if (!written.ok) {
                            written
                        } else {
                            val text = readVolumeText(session, includeMuted = false)
                            LanDriverResult(true, text ?: written.text)
                        }
                    }
                    LanAction.VolumeGet -> {
                        val volume = readVolume(session)
                        if (volume == null) {
                            fail("No pude leer el volumen de la TV.")
                        } else {
                            LanDriverResult(true, volumeText(volume, includeMuted = true))
                        }
                    }
                    LanAction.MuteOn -> requestOk(
                        session,
                        "ssap://audio/setMute",
                        LgProtocol.setMutePayload(true),
                        name = "Silenciada.",
                    )
                    LanAction.MuteOff -> requestOk(
                        session,
                        "ssap://audio/setMute",
                        LgProtocol.setMutePayload(false),
                        name = "Sonido activado.",
                    )
                    is LanAction.Launch -> launch(session, device, action.query)
                    is LanAction.OpenUrl -> requestOk(
                        session,
                        "ssap://system.launcher/open",
                        LgProtocol.openUrlPayload(action.url),
                        name = "Abriendo el enlace.",
                    )
                    is LanAction.Input -> requestOk(
                        session,
                        "ssap://tv/switchInput",
                        LgProtocol.inputPayload(LgProtocol.inputId(action.name)),
                        name = "Cambiando a «${action.name}».",
                    )
                    LanAction.Info -> info(session, device)
                    is LanAction.SendText -> sendText(session, action.text)
                    else -> {
                        val button = LgProtocol.buttonFor(action)
                            ?: return@withContext fail("Esa tecla no está disponible en esta TV.")
                        sendButton(session, device, button)
                    }
                }
            } finally {
                session.close()
            }
        }
    }

    // --- commands ---------------------------------------------------------

    private suspend fun launch(
        session: Session,
        device: LanDevice,
        query: String,
    ): LanDriverResult {
        val direct = LgProtocol.appIdFor(query)
        if (direct != null) {
            return requestOk(
                session,
                "ssap://system.launcher/launch",
                LgProtocol.launchPayload(direct),
                name = "Abriendo «${query}».",
            )
        }
        val list = request(session, "req_apps", "ssap://com.webos.applicationManager/listApps")
        val apps = LgProtocol.parseApps(list?.get("payload")?.let { it as? JsonObject }?.get("apps"))
        val appId = LgProtocol.matchApp(query, apps)
            ?: return fail("No encontré «${query}» en la TV.")
        return requestOk(
            session,
            "ssap://system.launcher/launch",
            LgProtocol.launchPayload(appId),
            name = "Abriendo «${query}».",
        )
    }

    private suspend fun info(session: Session, device: LanDevice): LanDriverResult {
        val response = request(
            session,
            "req_info",
            "ssap://com.webos.service.tv.systemproperty/getSystemInfo",
            LgProtocol.systemInfoPayload(),
        )
        val payload = response?.get("payload") as? JsonObject
        val model = payload?.string("modelName") ?: device.model
        val firmware = payload?.string("firmwareVersion") ?: payload?.string("sdkVersion")
        val details = listOfNotNull(model, firmware).joinToString(" · ")
        return LanDriverResult(
            true,
            if (details.isBlank()) device.name else "${device.name}: $details",
        )
    }

    private suspend fun sendButton(
        session: Session,
        device: LanDevice,
        button: String,
    ): LanDriverResult {
        val response = request(
            session,
            "req_pointer",
            "ssap://com.webos.service.networkinput/getPointerInputSocket",
        )
        val path = (response?.get("payload") as? JsonObject)?.string("socketPath")
            ?: return fail("La TV no abrió el canal de teclas.")
        val socket = openRaw(path)
            ?: return fail("No pude abrir el canal de teclas de la TV.")
        return try {
            socket.send(LgProtocol.buttonMessage(button))
            LanDriverResult(true, "Tecla enviada.")
        } finally {
            socket.close(1000, null)
        }
    }

    // --- volume (home-control live fix) -------------------------------------

    private suspend fun volumeSteps(
        session: Session,
        up: Boolean,
        steps: Int,
    ): LanDriverResult {
        val count = steps.coerceIn(1, 50)
        repeat(count) {
            val response = request(
                session,
                "req_volume_step",
                if (up) "ssap://audio/volumeUp" else "ssap://audio/volumeDown",
            ) ?: return fail("La TV no respondió.")
            val payload = response["payload"] as? JsonObject
            if (LgCarePayloads.returnValue(payload) == false) {
                return fail(
                    LgCarePayloads.errorText(payload) ?: "La TV rechazó el cambio de volumen."
                )
            }
            delay(VOLUME_STEP_MS)
        }
        val current = readVolumeText(session, includeMuted = false)
        return LanDriverResult(
            true,
            (if (up) "Subiendo el volumen." else "Bajando el volumen.") +
                (current?.let { " $it" } ?: ""),
        )
    }

    private suspend fun readVolume(session: Session): LgVolume? {
        val response = request(session, "req_volume_get", "ssap://audio/getVolume")
            ?: return null
        return LgProtocol.parseVolume(response["payload"] as? JsonObject)
    }

    private suspend fun readVolumeText(session: Session, includeMuted: Boolean): String? =
        readVolume(session)?.let { volumeText(it, includeMuted) }

    private fun volumeText(volume: LgVolume, includeMuted: Boolean): String =
        "Volumen: ${volume.level}/${volume.max}" +
            if (includeMuted && volume.muted) " (silenciado)" else ""

    // --- care (home-control T7) --------------------------------------------

    suspend fun careReadSettings(
        device: LanDevice,
        category: String,
        keys: List<String>,
    ): Map<String, String?> = withContext(Dispatchers.IO) {
        withCareSession(device) { session -> readSettingsIn(session, category, keys) }
    }

    suspend fun careApplySettings(
        device: LanDevice,
        category: String,
        settings: Map<String, String>,
        luna: Boolean,
    ): LgCareWrite = withContext(Dispatchers.IO) {
        withCareSession(device) { session ->
            val keys = settings.keys.toList()
            val originals = readSettingsIn(session, category, keys)
            writeSettingsIn(session, category, settings, luna)
            val after = readSettingsIn(session, category, keys)
            LgCareWrite(
                originals = originals,
                after = after,
                verified = settings.all { (key, value) -> after[key] == value },
            )
        }
    }

    suspend fun careRevertSettings(
        device: LanDevice,
        category: String,
        originals: Map<String, String?>,
        luna: Boolean,
    ): LgCareWrite = withContext(Dispatchers.IO) {
        withCareSession(device) { session ->
            val writes = originals.filterValues { !it.isNullOrBlank() }
                .mapValues { (_, value) -> value.orEmpty() }
            if (writes.isEmpty()) {
                return@withCareSession LgCareWrite(originals, emptyMap(), verified = true)
            }
            val before = readSettingsIn(session, category, writes.keys.toList())
            writeSettingsIn(session, category, writes, luna)
            val after = readSettingsIn(session, category, writes.keys.toList())
            LgCareWrite(
                originals = before,
                after = after,
                verified = writes.all { (key, value) -> after[key] == value },
            )
        }
    }

    suspend fun careUpdateInfo(device: LanDevice): LgUpdateInfo = withContext(Dispatchers.IO) {
        withCareSession(device) { session ->
            val update = request(
                session,
                "req_update_info",
                "ssap://com.webos.service.update/getCurrentSWInformation",
            ) ?: throw IOException("La TV no respondió.")
            val updateInfo = LgCarePayloads.parseUpdateInfo(update["payload"] as? JsonObject)
            val system = request(
                session,
                "req_system_info",
                "ssap://com.webos.service.tv.systemproperty/getSystemInfo",
                LgProtocol.systemInfoPayload(),
            )
            val systemInfo = LgCarePayloads.parseSystemInfo(system?.get("payload") as? JsonObject)
            LgUpdateInfo(
                model = updateInfo.model ?: systemInfo.model,
                version = updateInfo.version ?: systemInfo.version,
                firmware = updateInfo.firmware ?: systemInfo.firmware,
            )
        }
    }

    /** Opens the TV's own settings app (guided options). */
    suspend fun careOpenSettings(device: LanDevice): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            withCareSession(device) { session ->
                val response = request(
                    session,
                    "req_open_settings",
                    "ssap://system.launcher/launch",
                    buildJsonObject { put("id", "com.palm.app.settings") },
                )
                LgCarePayloads.returnValue(response?.get("payload") as? JsonObject) != false
            }
        }.getOrDefault(false)
    }

    private suspend fun <T> withCareSession(
        device: LanDevice,
        block: suspend (Session) -> T,
    ): T {
        val clientKey = credentials.get(device.id)?.clientKey
            ?: throw IOException("Vincula la TV primero.")
        val opened = open(device, clientKey, LgProtocol.REQUEST_TIMEOUT_MS)
        val session = opened.session
            ?: throw IOException(opened.error ?: "No pude conectar con la TV.")
        return try {
            block(session)
        } finally {
            session.close()
        }
    }

    private suspend fun readSettingsIn(
        session: Session,
        category: String,
        keys: List<String>,
    ): Map<String, String?> {
        val response = request(
            session,
            "req_get_settings",
            "ssap://settings/getSystemSettings",
            LgCarePayloads.readPayload(category, keys),
        ) ?: throw IOException("La TV no respondió.")
        val payload = response["payload"] as? JsonObject
        val accepted = LgCarePayloads.accepted(payload)
            ?: throw IOException(
                LgCarePayloads.errorText(payload) ?: "La TV rechazó la lectura."
            )
        return LgCarePayloads.parseSettings(accepted)
    }

    private suspend fun writeSettingsIn(
        session: Session,
        category: String,
        settings: Map<String, String>,
        luna: Boolean,
    ) {
        if (luna) {
            val created = request(
                session,
                "req_create_alert",
                "ssap://system.notifications/createAlert",
                LgCarePayloads.alertPayload(category, settings),
            ) ?: throw IOException("La TV no respondió al aviso.")
            val payload = created["payload"] as? JsonObject
            val alertId = LgCarePayloads.parseAlertId(payload)
                ?: throw IOException(
                    LgCarePayloads.errorText(payload) ?: "La TV no devolvió el aviso."
                )
            request(
                session,
                "req_close_alert",
                "ssap://system.notifications/closeAlert",
                LgCarePayloads.closeAlertPayload(alertId),
            )
        } else {
            val response = request(
                session,
                "req_set_settings",
                "ssap://settings/setSystemSettings",
                LgCarePayloads.writePayload(category, settings),
            ) ?: throw IOException("La TV no respondió.")
            val payload = response["payload"] as? JsonObject
            if (LgCarePayloads.returnValue(payload) == false) {
                throw IOException(
                    LgCarePayloads.errorText(payload) ?: "La TV rechazó el cambio."
                )
            }
        }
    }

    /**
     * Phone-keyboard typing (C4). webOS only accepts text once the TV's
     * on-screen keyboard is open and IDUPI registered as its remote keyboard;
     * `insertText` then types the value at the cursor of that field.
     */
    private suspend fun sendText(session: Session, text: String): LanDriverResult {
        val clean = text.take(MAX_TEXT_CHARS)
        if (clean.isBlank()) return fail("Escribe algo para enviarlo a la TV.")
        val registered = request(
            session,
            "req_ime_register",
            LgProtocol.IME_URI,
            LgProtocol.imeRegisterPayload(),
        )
        val payload = registered?.get("payload") as? JsonObject
        if (LgCarePayloads.returnValue(payload) == false) {
            val error = LgCarePayloads.errorText(payload)
            return fail(
                if (error.isNullOrBlank()) {
                    "Abre el teclado en la TV y vuelve a intentar: webOS solo recibe " +
                        "texto mientras su teclado está en pantalla."
                } else {
                    "La TV no aceptó el teclado: $error"
                }
            )
        }
        return requestOk(
            session,
            "ssap://com.webos.service.ime/insertText",
            LgProtocol.imeInsertTextPayload(clean),
            name = "Texto enviado a la TV.",
        )
    }

    // --- SSAP transport ---------------------------------------------------

    private data class OpenResult(val session: Session?, val error: String?)

    private sealed interface Handshake {
        data class Ok(val session: Session) : Handshake
        data object Refused : Handshake
        data object Timeout : Handshake
        data object Unreachable : Handshake
    }

    private suspend fun open(
        device: LanDevice,
        clientKey: String?,
        timeoutMs: Long,
    ): OpenResult = withContext(Dispatchers.IO) {
        val hosts = listOf(
            "wss://${device.ip}:$WSS_PORT",
            "ws://${device.ip}:$WS_PORT",
        )
        for (url in hosts) {
            val outcome = runCatching { handshake(url, clientKey, timeoutMs) }
                .getOrElse { error ->
                    if (error is CancellationException) throw error
                    Log.w(TAG, "handshake failed: ${error.javaClass.simpleName}")
                    Handshake.Unreachable
                }
            when (outcome) {
                is Handshake.Ok -> return@withContext OpenResult(outcome.session, null)
                Handshake.Refused -> return@withContext OpenResult(
                    null,
                    "La TV rechazó la vinculación. Vuelve a vincularla.",
                )
                Handshake.Timeout -> return@withContext OpenResult(
                    null,
                    if (clientKey == null) {
                        "La TV no respondió. Acepta el aviso en su pantalla y vuelve a intentar."
                    } else {
                        "La TV no respondió."
                    },
                )
                Handshake.Unreachable -> Unit
            }
        }
        OpenResult(
            null,
            "No pude conectarme a la TV. Revisa que esté encendida y en la misma Wi-Fi.",
        )
    }

    private suspend fun handshake(url: String, clientKey: String?, timeoutMs: Long): Handshake {
        val incoming = Channel<JsonObject>(Channel.UNLIMITED)
        var failed = false
        val listener = object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                val parsed = runCatching {
                    json.parseToJsonElement(text) as? JsonObject
                }.getOrNull() ?: return
                incoming.trySend(parsed)
            }

            override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = Unit

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failed = true
                incoming.close()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                incoming.close()
            }
        }
        val socket = clientFor(url).newWebSocket(
            Request.Builder().url(url).build(),
            listener,
        )
        socket.send(LgProtocol.registerMessage(clientKey))
        // Interim `response` frames (the prompt is on screen) keep waiting
        // until `registered`, a refusal, or the timeout.
        var refusedType: String? = null
        val registered = withTimeoutOrNull(timeoutMs) {
            var found: JsonObject? = null
            while (found == null) {
                val message = incoming.receiveCatching().getOrNull() ?: return@withTimeoutOrNull null
                when (LgProtocol.registerVerdict(message)) {
                    LgProtocol.RegisterVerdict.REGISTERED -> found = message
                    LgProtocol.RegisterVerdict.WAITING -> Log.i(TAG, "register waiting for the TV prompt")
                    LgProtocol.RegisterVerdict.REFUSED -> {
                        refusedType = message.string("type")
                        return@withTimeoutOrNull null
                    }
                }
            }
            found
        }
        if (registered == null) {
            socket.cancel()
            incoming.close()
            refusedType?.let {
                Log.w(TAG, "register refused type=$it")
                return Handshake.Refused
            }
            return if (failed) Handshake.Unreachable else Handshake.Timeout
        }
        return Handshake.Ok(Session(url, socket, incoming, registered))
    }

    private suspend fun request(
        session: Session,
        id: String,
        uri: String,
        payload: JsonObject = JsonObject(emptyMap()),
    ): JsonObject? {
        session.socket.send(LgProtocol.requestMessage(id, uri, payload))
        return withTimeoutOrNull(LgProtocol.REQUEST_TIMEOUT_MS) {
            var result: JsonObject? = null
            while (result == null) {
                val message = session.messages.receiveCatching().getOrNull()
                if (message == null) return@withTimeoutOrNull null
                if (message.string("id") == id) result = message
            }
            result
        }
    }

    private suspend fun requestOk(
        session: Session,
        uri: String,
        payload: JsonObject = JsonObject(emptyMap()),
        name: String,
    ): LanDriverResult {
        val response = request(session, "req_${nextId()}", uri, payload)
            ?: return fail("La TV no respondió.")
        val payloadJson = response["payload"] as? JsonObject
        val returnValue = (payloadJson?.get("returnValue") as? JsonPrimitive)?.booleanOrNull
        if (returnValue == false) {
            val error = payloadJson.string("errorText")
            return fail(
                if (error.isNullOrBlank()) "La TV rechazó la acción." else "La TV rechazó: $error"
            )
        }
        return LanDriverResult(true, name)
    }

    private suspend fun discoverMac(session: Session): String? {
        val response = request(
            session,
            "req_net",
            "ssap://com.webos.service.networkinterface/getInfo",
        ) ?: return null
        return LgProtocol.findMac(response["payload"])
    }

    private suspend fun openRaw(path: String): WebSocket? = withContext(Dispatchers.IO) {
        // The pointer socket comes from the TV, but the trusted TLS client only
        // ever talks to a private IPv4 address.
        val host = runCatching { URI(path).host }.getOrNull()
        if (host == null || !LanAddresses.isPrivateIpv4(host)) return@withContext null
        runCatching {
            clientFor(path).newWebSocket(
                Request.Builder().url(path).build(),
                listener(Channel(Channel.UNLIMITED)),
            )
        }.getOrNull()
    }

    private fun clientFor(url: String): OkHttpClient =
        if (url.startsWith("wss://")) lanTrustAllClient else normalClient

    private fun listener(incoming: Channel<JsonObject>) = object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, text: String) {
            val parsed = runCatching {
                json.parseToJsonElement(text) as? JsonObject
            }.getOrNull() ?: return
            incoming.trySend(parsed)
        }

        override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = Unit

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            incoming.close()
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            incoming.close()
        }
    }

    private class Session(
        val url: String,
        val socket: WebSocket,
        val messages: Channel<JsonObject>,
        val registered: JsonObject,
    ) {
        fun close() {
            runCatching { socket.close(1000, null) }
            messages.close()
        }
    }

    private fun fail(text: String) = LanDriverResult(false, text)

    private fun nextId(): String = (++requestCounter).toString()

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull

    private companion object {
        const val TAG = "IdupiLan"
        const val VOLUME_STEP_MS = 120L
        const val MAX_TEXT_CHARS = 200
        const val WSS_PORT = 3001
        const val WS_PORT = 3000
        const val NOT_LOCAL = "La dirección de la TV no es de la red local."

        var requestCounter = 0
    }
}
