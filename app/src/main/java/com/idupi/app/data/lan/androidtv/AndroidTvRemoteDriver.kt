package com.idupi.app.data.lan.androidtv

import android.content.Context
import android.util.Log
import com.idupi.app.data.lan.LanAction
import com.idupi.app.data.lan.LanDevice
import com.idupi.app.data.lan.LanDriver
import com.idupi.app.data.lan.LanDriverResult
import com.idupi.app.data.lan.LanPowerOn
import com.idupi.app.data.lan.LanSecretStore
import com.idupi.app.data.lan.PowerOnPlan
import java.io.ByteArrayOutputStream
import java.net.SocketTimeoutException
import java.security.KeyStore
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Android TV / Google TV Remote v2 driver (lan-devices T2), implementing the
 * research notes exactly: client RSA identity, pairing on 6467 with the
 * six-hex PIN digest, remote session on 6466 with the feature handshake and
 * PING/KEY/POWER/VOLUME/APP_LINK only, 60 s idle session, and a pinned server
 * key that forces re-pairing when the TV's certificate changes.
 */
class AndroidTvRemoteDriver(
    context: Context,
    private val powerOn: LanPowerOn = LanPowerOn(context),
) : LanDriver {

    override val id: String = DRIVER_ID

    override val actions: List<LanAction> = listOf(
        LanAction.PowerOff,
        LanAction.PowerOn,
        LanAction.VolumeUp(),
        LanAction.VolumeDown(),
        LanAction.VolumeSet(0),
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
        LanAction.Menu,
        LanAction.Info,
        LanAction.TvSearch,
        LanAction.SendText(""),
        LanAction.Launch(""),
        LanAction.OpenUrl(""),
    )

    private val identityStore = TvIdentityStore(context)
    private val pins = LanSecretStore(context, "androidtv-pins.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pendingPairing = ConcurrentHashMap<String, PairingSession>()
    private val pairingCleanup = ConcurrentHashMap<String, Job>()
    private val remotes = ConcurrentHashMap<String, RemoteSession>()
    private val idleJobs = ConcurrentHashMap<String, Job>()

    override fun matches(device: LanDevice): Boolean =
        device.services.any {
            com.idupi.app.data.lan.LanRegistry.normalizeService(it).startsWith("_androidtvremote2")
        }

    override suspend fun pair(device: LanDevice, pin: String?): LanDriverResult =
        withContext(Dispatchers.IO) {
            if (pin != null) return@withContext submitPin(device, pin)
            val loaded = runCatching { identityStore.loadOrCreate() }.getOrNull()
                ?: return@withContext fail("No pude leer la identidad de IDUPI.")
            if (loaded.regenerated) pins.clear()
            if (pins.get(device.id) != null) {
                return@withContext LanDriverResult(true, "Ya está vinculada «${device.name}».")
            }
            startPairing(device)
        }

    override suspend fun execute(device: LanDevice, action: LanAction): LanDriverResult =
        withContext(Dispatchers.IO) {
            when (action) {
                LanAction.PowerOff -> sendKey(device, TvKeys.POWER, "Apagando «${device.name}».")
                LanAction.PowerOn -> turnOn(device)
                is LanAction.VolumeUp -> volumeSteps(device, up = true, action.steps)
                is LanAction.VolumeDown -> volumeSteps(device, up = false, action.steps)
                is LanAction.VolumeSet -> volumeSet(device, action.value)
                LanAction.VolumeGet -> volumeGet(device)
                LanAction.MuteOn, LanAction.MuteOff ->
                    sendKey(device, TvKeys.MUTE, "Silencio alternado.")
                LanAction.Home -> sendKey(device, TvKeys.HOME, "Inicio.")
                LanAction.Back -> sendKey(device, TvKeys.BACK, "Atrás.")
                LanAction.Up -> sendKey(device, TvKeys.UP, "Arriba.")
                LanAction.Down -> sendKey(device, TvKeys.DOWN, "Abajo.")
                LanAction.Left -> sendKey(device, TvKeys.LEFT, "Izquierda.")
                LanAction.Right -> sendKey(device, TvKeys.RIGHT, "Derecha.")
                LanAction.Ok -> sendKey(device, TvKeys.OK, "OK.")
                LanAction.Play, LanAction.Pause ->
                    sendKey(device, TvKeys.PLAY_PAUSE, "Reproducir o pausar.")
                LanAction.Menu -> sendKey(device, TvKeys.MENU, "Menú.")
                LanAction.TvSearch -> sendKey(
                    device,
                    TvKeys.SEARCH,
                    "Abriendo la búsqueda de la TV.",
                )
                is LanAction.SendText -> sendText(device, action.text)
                is LanAction.Launch -> {
                    val link = TvRemoteApps.linkFor(action.query)
                        ?: return@withContext fail(
                            "No conozco esa app. Puedo abrir: " +
                                TvRemoteApps.supportedNames.joinToString(", ") + "."
                        )
                    sendAppLink(device, link, "Abriendo «${action.query}».")
                }
                is LanAction.OpenUrl -> {
                    if (!action.url.startsWith("http://", ignoreCase = true) &&
                        !action.url.startsWith("https://", ignoreCase = true)
                    ) {
                        return@withContext fail("El enlace no es http(s).")
                    }
                    sendAppLink(device, action.url, "Abriendo el enlace.")
                }
                LanAction.Info -> LanDriverResult(
                    true,
                    "${device.name} (Android TV, ${device.ip})",
                )
                else -> fail("Esa acción no está disponible en Android TV.")
            }
        }

    /**
     * Turns the TV on (C2). When the remote session is reachable, a POWER key
     * wakes it; when it is off and only Wake-on-LAN can reach it, send the
     * magic packet and poll for the session. The key path is tried only if the
     * MAC is unknown, because WoL is reliable on a fully-off set.
     */
    private suspend fun turnOn(device: LanDevice): LanDriverResult {
        val mac = device.mac
        if (mac.isNullOrBlank()) {
            return sendKey(device, TvKeys.POWER, "Enviando encendido. Solo funciona si la TV está alcanzable.")
        }
        return powerOn.powerOn(
            name = device.name,
            mac = mac,
            ip = device.ip,
            ports = PowerOnPlan.probePorts(device),
            hint = PowerOnPlan.hint(id),
        )
    }

    // --- pairing ----------------------------------------------------------

    private fun startPairing(device: LanDevice): LanDriverResult {
        if (!com.idupi.app.data.lan.LanAddresses.isPrivateIpv4(device.ip)) {
            return fail("La dirección de la TV no es de la red local.")
        }
        pendingPairing.remove(device.id)?.close()
        pairingCleanup.remove(device.id)?.cancel()

        val loaded = runCatching { identityStore.loadOrCreate() }.getOrNull()
            ?: return fail("No pude leer la identidad de IDUPI.")
        val channel = runCatching { openChannel(device.ip, PAIR_PORT, loaded.credentials) }
            .getOrElse {
                Log.w(TAG, "pair connect failed: ${it.javaClass.simpleName}")
                return fail("No pude conectar con la TV para vincularla.")
            }
        val clientPublic = loaded.credentials.certificate.publicKey as? RSAPublicKey
        val serverPublic = channel.serverPublicKey
        if (clientPublic == null || serverPublic == null) {
            channel.close()
            return fail("La TV no presentó una clave RSA válida.")
        }
        return try {
            channel.writeFrame(
                TvPairingCodec.encode(
                    PairingMessage(
                        pairingRequest = PairingRequest("atvremote", CLIENT_NAME),
                    )
                )
            )
            val ack = awaitPairing(channel, PAIR_STEP_TIMEOUT_MS) { it.pairingRequestAck != null }
                ?: return pairingFailure(channel, "La TV no respondió al saludo.")
            if (ack.status != PairingMessage.STATUS_OK) {
                return pairingFailure(channel, pairingStatusText(ack.status))
            }
            channel.writeFrame(
                TvPairingCodec.encode(
                    PairingMessage(
                        options = PairingOptions(
                            inputEncodings = listOf(
                                PairingEncodingSpec(PairingEncodingType.HEXADECIMAL, 6),
                            ),
                            preferredRole = PairingRole.INPUT,
                        )
                    )
                )
            )
            val options = awaitPairing(channel, PAIR_STEP_TIMEOUT_MS) { it.options != null }
                ?: return pairingFailure(channel, "La TV no ofreció el código.")
            if (options.status != PairingMessage.STATUS_OK) {
                return pairingFailure(channel, pairingStatusText(options.status))
            }
            channel.writeFrame(
                TvPairingCodec.encode(
                    PairingMessage(
                        configuration = PairingConfiguration(
                            PairingEncodingSpec(PairingEncodingType.HEXADECIMAL, 6),
                            PairingRole.INPUT,
                        )
                    )
                )
            )
            val configured = awaitPairing(channel, PAIR_STEP_TIMEOUT_MS) {
                it.configurationAck
            } ?: return pairingFailure(channel, "La TV no confirmó la configuración.")
            if (configured.status != PairingMessage.STATUS_OK) {
                return pairingFailure(channel, pairingStatusText(configured.status))
            }

            val session = PairingSession(
                deviceId = device.id,
                channel = channel,
                clientPublic = clientPublic,
                serverPublic = serverPublic,
            )
            pendingPairing[device.id] = session
            pairingCleanup[device.id] = scope.launch {
                delay(PAIRING_SESSION_MS)
                if (pendingPairing.remove(device.id) === session) session.close()
            }
            LanDriverResult(
                true,
                "Escribe el PIN de 6 dígitos que muestra la TV.",
                needsPin = true,
            )
        } catch (cancelled: CancellationException) {
            channel.close()
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "pair failed: ${error.javaClass.simpleName}")
            pairingFailure(channel, "No pude completar la vinculación con la TV.")
        }
    }

    private fun submitPin(device: LanDevice, pin: String): LanDriverResult {
        if (!TvPairing.isValidPin(pin)) {
            return fail("El PIN son 6 dígitos hexadecimales, como 0A1B2C.")
        }
        val session = pendingPairing[device.id]
            ?: return fail("Pide primero el PIN de la TV con la vinculación.")
        return try {
            val secret = try {
                TvPairing.secretForPin(pin, session.clientPublic, session.serverPublic)
            } catch (_: TvPairing.BadPinException) {
                return fail("PIN incorrecto. Fíjate en el código de la TV y vuelve a vincular.")
            }
            session.channel.writeFrame(TvPairingCodec.encode(PairingMessage(secret = secret)))
            val ack = awaitPairing(session.channel, PAIR_STEP_TIMEOUT_MS) {
                it.secretAck != null || it.status != PairingMessage.STATUS_OK
            } ?: return fail("La TV no respondió. Vuelve a intentar.")
            when (ack.status) {
                PairingMessage.STATUS_OK -> {
                    if (ack.secretAck == null) return fail("La TV no confirmó el PIN.")
                    pins.put(device.id, pinOf(session.serverPublic))
                    Log.i(TAG, "paired pkg=${device.id}")
                    LanDriverResult(true, "Vinculada «${device.name}».")
                }
                PairingMessage.STATUS_BAD_SECRET ->
                    fail("PIN incorrecto. Fíjate en el código de la TV y vuelve a vincular.")
                PairingMessage.STATUS_BAD_CONFIGURATION ->
                    fail("La TV rechazó la configuración. Vuelve a vincular.")
                else -> fail("La TV rechazó la vinculación (${ack.status}).")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "pin failed: ${error.javaClass.simpleName}")
            fail("No pude enviar el PIN. Vuelve a vincular.")
        } finally {
            if (pendingPairing.remove(device.id) === session) session.close()
            pairingCleanup.remove(device.id)?.cancel()
        }
    }

    private fun awaitPairing(
        channel: TvTlsChannel,
        timeoutMs: Long,
        accept: (PairingMessage) -> Boolean,
    ): PairingMessage? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) return null
            val frame = channel.readFrame(remaining) ?: return null
            val message = runCatching { TvPairingCodec.decode(frame) }.getOrNull() ?: continue
            if (message.status != PairingMessage.STATUS_OK || accept(message)) return message
        }
    }

    private fun pairingFailure(channel: TvTlsChannel, text: String): LanDriverResult {
        channel.close()
        return fail(text)
    }

    private fun pairingStatusText(status: Int): String = when (status) {
        PairingMessage.STATUS_BAD_CONFIGURATION ->
            "La TV rechazó la configuración. Vuelve a intentar."
        PairingMessage.STATUS_BAD_SECRET -> "PIN incorrecto."
        else -> "La TV rechazó la vinculación ($status)."
    }

    // --- remote -----------------------------------------------------------

    private fun ensureRemote(device: LanDevice): RemoteSession? {
        val existing = remotes[device.id]
        if (existing != null && !existing.closed) return existing
        val loaded = runCatching { identityStore.loadOrCreate() }.getOrNull() ?: return null
        if (loaded.regenerated) {
            // A new client identity invalidates every Android TV pairing.
            pins.clear()
            return null
        }
        val storedPin = pins.get(device.id) ?: return null
        val channel = runCatching { openChannel(device.ip, REMOTE_PORT, loaded.credentials) }
            .getOrElse {
                Log.w(TAG, "remote connect failed: ${it.javaClass.simpleName}")
                return null
            }
        val serverPublic = channel.serverPublicKey
        if (serverPublic == null || pinOf(serverPublic) != storedPin) {
            channel.close()
            pins.remove(device.id)
            Log.w(TAG, "certificate changed pkg=${device.id}")
            return null
        }
        val session = RemoteSession(device.id, channel)
        val reader = scope.launch { readRemote(session, device) }
        session.reader = reader
        remotes[device.id] = session
        return session
    }

    private suspend fun readRemote(session: RemoteSession, device: LanDevice) {
        var negotiated = 0
        try {
            while (scope.isActive && !session.closed) {
                val frameBytes = session.channel.readFrame(READ_TIMEOUT_MS) ?: break
                val frame = runCatching { TvRemoteCodec.decode(frameBytes) }.getOrNull() ?: continue
                frame.configure?.let { configure ->
                    negotiated = TvFeatures.negotiate(configure.code1)
                    session.write(
                        TvRemoteCodec.encodeConfigure(
                            negotiated,
                            RemoteDeviceInfo(
                                model = device.model.orEmpty(),
                                vendor = device.manufacturer.orEmpty(),
                            ),
                        )
                    )
                }
                frame.setActive?.let {
                    session.write(TvRemoteCodec.encodeSetActive(negotiated))
                }
                frame.pingRequest?.let { ping ->
                    session.write(TvRemoteCodec.encodePingResponse(ping.val1))
                }
                frame.setVolumeLevel?.let { volume ->
                    session.volume = TvVolume(
                        level = volume.level.coerceIn(0, volume.max.coerceAtLeast(0)),
                        max = volume.max.coerceAtLeast(0),
                        muted = volume.muted,
                        atMillis = System.currentTimeMillis(),
                    )
                }
                frame.start?.let {
                    session.ready.complete(negotiated)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "remote read failed: ${error.javaClass.simpleName}")
        } finally {
            session.closed = true
            session.channel.close()
            if (!session.ready.isCompleted) session.ready.complete(0)
            remotes.remove(session.deviceId, session)
        }
    }

    // --- volume (home-control live fix) -----------------------------------

    private suspend fun volumeGet(device: LanDevice): LanDriverResult {
        val session = readySession(device)
            ?: return fail(volumeConnectError(device))
        val state = awaitVolume(session, VOLUME_INITIAL_WAIT_MS)
            ?: return fail("No pude leer el volumen de la TV.")
        session.touch()
        scheduleIdleClose(session)
        return LanDriverResult(true, volumeText(state, includeMuted = true))
    }

    private suspend fun volumeSet(device: LanDevice, requested: Int): LanDriverResult {
        val session = readySession(device)
            ?: return fail(volumeConnectError(device))
        val start = awaitVolume(session, VOLUME_INITIAL_WAIT_MS)
            ?: return fail("No pude leer el volumen de la TV.")
        val target = VolumeSetPlan.target(start.level, requested, start.max)
        if (start.level == target) {
            return LanDriverResult(true, volumeText(start, includeMuted = false))
        }
        idleJobs.remove(device.id)?.cancel()
        var seenAt = start.atMillis
        val finalLevel = VolumeSetPlan.run(
            start = start.level,
            target = target,
            max = start.max,
            read = {
                val updated = awaitVolumeChange(session, seenAt, VOLUME_READ_MS)
                if (updated != null) seenAt = updated.atMillis
                updated?.level
            },
            press = { direction ->
                sendVolumeKey(session, direction)
                delay(VOLUME_PRESS_SPACING_MS)
            },
        )
        session.touch()
        scheduleIdleClose(session)
        return LanDriverResult(true, "Volumen: $finalLevel/${start.max}")
    }

    private suspend fun volumeSteps(
        device: LanDevice,
        up: Boolean,
        steps: Int,
    ): LanDriverResult {
        val session = readySession(device)
            ?: return fail(volumeConnectError(device))
        idleJobs.remove(device.id)?.cancel()
        val count = steps.coerceIn(1, 50)
        val seenAt = session.volume?.atMillis ?: 0L
        repeat(count) {
            sendVolumeKey(session, if (up) 1 else -1)
            delay(VOLUME_PRESS_SPACING_MS)
        }
        session.touch()
        scheduleIdleClose(session)
        val state = awaitVolumeChange(session, seenAt, VOLUME_STEPS_WAIT_MS)
            ?: session.volume
        val suffix = state?.let { " " + volumeText(it, includeMuted = false) } ?: ""
        return LanDriverResult(
            true,
            (if (up) "Subiendo el volumen." else "Bajando el volumen.") + suffix,
        )
    }

    private suspend fun readySession(device: LanDevice): RemoteSession? {
        val session = ensureRemote(device) ?: return null
        val ready = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { session.ready.await() } != null
        if (!ready) {
            closeSession(session)
            return null
        }
        return session
    }

    private suspend fun sendVolumeKey(session: RemoteSession, direction: Int) {
        session.writeMutex.withLock {
            session.write(
                TvRemoteCodec.encodeKeyInject(
                    if (direction > 0) TvKeys.VOLUME_UP else TvKeys.VOLUME_DOWN,
                    TvRemoteCodec.DIRECTION_SHORT,
                )
            )
        }
    }

    private suspend fun awaitVolume(session: RemoteSession, timeoutMs: Long): TvVolume? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            session.volume?.let { return it }
            if (System.currentTimeMillis() >= deadline) return null
            delay(VOLUME_POLL_MS)
        }
    }

    private suspend fun awaitVolumeChange(
        session: RemoteSession,
        sinceMillis: Long,
        timeoutMs: Long,
    ): TvVolume? {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val volume = session.volume
            if (volume != null && volume.atMillis > sinceMillis) return volume
            if (System.currentTimeMillis() >= deadline) return null
            delay(VOLUME_POLL_MS)
        }
    }

    private fun volumeText(volume: TvVolume, includeMuted: Boolean): String =
        "Volumen: ${volume.level}/${volume.max}" +
            if (includeMuted && volume.muted) " (silenciado)" else ""

    private fun volumeConnectError(device: LanDevice): String =
        if (pins.get(device.id) == null) {
            "Vincula la TV primero."
        } else {
            "No pude conectar con la TV. Revisa que esté encendida y en la misma Wi-Fi."
        }

    private suspend fun sendKey(device: LanDevice, keyCode: Int, text: String): LanDriverResult =
        sendCommand(device, text) { session ->
            session.write(TvRemoteCodec.encodeKeyInject(keyCode))
        }

    private suspend fun sendAppLink(device: LanDevice, link: String, text: String): LanDriverResult =
        sendCommand(device, text) { session ->
            session.write(TvRemoteCodec.encodeAppLink(link))
        }

    /**
     * Types [text] into the TV's focused field through the IME feature (C4).
     * The counters are 0 until the TV reports a field status; the TV accepts a
     * batch edit with a fresh counter at the start of a session.
     */
    private suspend fun sendText(device: LanDevice, text: String): LanDriverResult {
        val clean = text.take(MAX_TEXT_CHARS)
        if (clean.isBlank()) return fail("Escribe algo para enviarlo a la TV.")
        return sendCommand(device, "Texto enviado a la TV.") { session ->
            session.write(TvRemoteCodec.encodeImeText(clean))
        }
    }

    private suspend fun sendCommand(
        device: LanDevice,
        text: String,
        block: suspend (RemoteSession) -> Unit,
    ): LanDriverResult {
        val session = ensureRemote(device)
            ?: return fail(
                if (pins.get(device.id) == null) {
                    "Vincula la TV primero."
                } else {
                    "No pude conectar con la TV. Revisa que esté encendida y en la misma Wi-Fi."
                }
            )
        return try {
            val ready = withTimeoutOrNull(CONNECT_TIMEOUT_MS) { session.ready.await() } != null
            if (!ready || session.closed) {
                closeSession(session)
                return fail("La TV no completó la conexión remota.")
            }
            session.writeMutex.withLock { block(session) }
            session.touch()
            scheduleIdleClose(session)
            LanDriverResult(true, text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "remote command failed: ${error.javaClass.simpleName}")
            closeSession(session)
            fail("La TV cortó la conexión. Revisa que siga encendida.")
        }
    }

    private fun scheduleIdleClose(session: RemoteSession) {
        idleJobs.remove(session.deviceId)?.cancel()
        idleJobs[session.deviceId] = scope.launch {
            delay(IDLE_CLOSE_MS)
            if (!session.closed) closeSession(session)
        }
    }

    private fun closeSession(session: RemoteSession) {
        session.closed = true
        runCatching { session.channel.close() }
        session.reader?.cancel()
        remotes.remove(session.deviceId, session)
        idleJobs.remove(session.deviceId)?.cancel()
    }

    // --- TLS --------------------------------------------------------------

    private fun openChannel(
        ip: String,
        port: Int,
        credentials: TvCredentials,
    ): TvTlsChannel {
        val keyStore = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(
                "client",
                credentials.privateKey,
                PASSWORD,
                arrayOf(credentials.certificate),
            )
        }
        val keyManagers = KeyManagerFactory.getInstance(
            KeyManagerFactory.getDefaultAlgorithm()
        ).apply { init(keyStore, PASSWORD) }.keyManagers
        val context = SSLContext.getInstance("TLS").apply {
            init(keyManagers, TRUST_ANY, SecureRandom())
        }
        val socket = context.socketFactory.createSocket(ip, port) as SSLSocket
        socket.soTimeout = READ_TIMEOUT_MS.toInt()
        socket.startHandshake()
        return TvTlsChannel(socket)
    }

    private fun pinOf(key: RSAPublicKey): String =
        java.security.MessageDigest.getInstance("SHA-256")
            .digest(key.encoded)
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }

    private fun fail(text: String) = LanDriverResult(false, text)

    private data class PairingSession(
        val deviceId: String,
        val channel: TvTlsChannel,
        val clientPublic: RSAPublicKey,
        val serverPublic: RSAPublicKey,
    ) {
        fun close() = channel.close()
    }

    private class RemoteSession(
        val deviceId: String,
        val channel: TvTlsChannel,
    ) {
        val ready = CompletableDeferred<Int>()
        val writeMutex = Mutex()

        @Volatile
        var closed = false

        @Volatile
        var volume: TvVolume? = null

        @Volatile
        var lastUsedMillis: Long = System.currentTimeMillis()

        var reader: Job? = null

        fun touch() {
            lastUsedMillis = System.currentTimeMillis()
        }

        fun write(payload: ByteArray) = channel.writeFrame(payload)
    }

    /** TLS channel with varint framing; reads and writes use separate locks. */
    private class TvTlsChannel(private val socket: SSLSocket) {

        private val input = socket.inputStream
        private val output = socket.outputStream
        private val decoder = TvFrameDecoder()
        private val pending = ArrayDeque<ByteArray>()
        private val readLock = Any()
        private val writeLock = Any()

        val serverPublicKey: RSAPublicKey? = runCatching {
            (socket.session.peerCertificates.firstOrNull() as? X509Certificate)
                ?.publicKey as? RSAPublicKey
        }.getOrNull()

        fun writeFrame(payload: ByteArray) {
            synchronized(writeLock) {
                val header = ByteArrayOutputStream()
                var size = payload.size
                while (true) {
                    if (size and 0x7F.inv() == 0) {
                        header.write(size)
                        break
                    }
                    header.write((size and 0x7F) or 0x80)
                    size = size ushr 7
                }
                output.write(header.toByteArray())
                output.write(payload)
                output.flush()
            }
        }

        fun readFrame(timeoutMs: Long): ByteArray? = synchronized(readLock) {
            pending.removeFirstOrNull()?.let { return it }
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                socket.soTimeout = remaining.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                val buffer = ByteArray(READ_BUFFER)
                val count = try {
                    input.read(buffer)
                } catch (_: SocketTimeoutException) {
                    return null
                }
                if (count < 0) return null
                val frames = runCatching { decoder.feed(buffer, 0, count) }.getOrNull()
                    ?: return null
                pending.addAll(frames)
                pending.removeFirstOrNull()?.let { return it }
            }
            @Suppress("UNREACHABLE_CODE")
            return null
        }

        fun close() {
            runCatching { socket.close() }
        }

        private companion object {
            const val READ_BUFFER = 4096
        }
    }

    private data class TvVolume(
        val level: Int,
        val max: Int,
        val muted: Boolean,
        val atMillis: Long,
    )

    companion object {
        const val DRIVER_ID = "android-tv"
        private const val TAG = "IdupiLan"
        private const val CLIENT_NAME = "IDUPI"
        private const val PAIR_PORT = 6467
        private const val REMOTE_PORT = 6466
        private const val PAIR_STEP_TIMEOUT_MS = 5_000L
        private const val PAIRING_SESSION_MS = 120_000L
        private const val CONNECT_TIMEOUT_MS = 5_000L
        private const val READ_TIMEOUT_MS = 65_000L
        private const val IDLE_CLOSE_MS = 60_000L
        private const val VOLUME_PRESS_SPACING_MS = 120L
        private const val VOLUME_READ_MS = 400L
        private const val VOLUME_INITIAL_WAIT_MS = 1_500L
        private const val VOLUME_STEPS_WAIT_MS = 800L
        private const val VOLUME_POLL_MS = 25L
        private const val MAX_TEXT_CHARS = 200
        private val PASSWORD = charArrayOf('i', 'd', 'u', 'p', 'i')

        private val TRUST_ANY = arrayOf<TrustManager>(
            object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) =
                    Unit

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?,
                    authType: String?,
                ) = Unit

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
        )
    }
}
