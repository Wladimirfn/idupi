package com.idupi.app.data.xiaomi.miio

import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import com.idupi.app.data.xiaomi.store.XiaomiStoredDevice
import java.net.InetAddress
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** One typed outcome of a miIO call; nothing throws to the UI or the command. */
sealed interface MiioResult<out T> {
    data class Ok<T>(val value: T) : MiioResult<T>

    /** No hello reply inside the timeout, also after rediscovery. */
    data class Unreachable(val reason: String = "sin respuesta") : MiioResult<Nothing>

    /** The device answered but the checksum does not match the stored token. */
    data object TokenRejected : MiioResult<Nothing>

    /** `-32601`: the firmware does not speak the MiOT methods. */
    data object MethodNotFound : MiioResult<Nothing>

    /** The device answered with an error code (not -32601). */
    data class DeviceError(val code: Int) : MiioResult<Nothing>

    data class ProtocolError(val reason: String) : MiioResult<Nothing>
}

data class MiioPropertyKey(val siid: Int, val piid: Int)

data class MiioPropertyWrite(val siid: Int, val piid: Int, val value: JsonElement)

data class MiioPropertyValue(
    val siid: Int,
    val piid: Int,
    val code: Int,
    val value: JsonElement?,
)

data class MiioActionCall(
    val siid: Int,
    val aiid: Int,
    val input: JsonElement? = null,
)

/** `miIO.info` result; the MAC is kept for diagnostics only and never logged. */
data class MiioDeviceInfo(
    val model: String? = null,
    val firmware: String? = null,
    val hardware: String? = null,
    val mac: String? = null,
)

/** The miIO operations the controller needs; [MiioClient] is the real one. */
interface MiioControl {
    suspend fun hello(): MiioResult<MiioHello>
    suspend fun info(): MiioResult<MiioDeviceInfo>
    suspend fun getProperties(keys: List<MiioPropertyKey>): MiioResult<List<MiioPropertyValue>>
    suspend fun setProperties(writes: List<MiioPropertyWrite>): MiioResult<List<MiioPropertyValue>>
    suspend fun action(call: MiioActionCall): MiioResult<Unit>
}

/**
 * Local control of one Wi-Fi device over UDP 54321 (research §2).
 *
 * Hello bootstraps the session (did + stamp); a request stamp is the last
 * reply stamp plus the seconds elapsed since it arrived. Every request is
 * retried [retries] times after a ~2 s timeout. When the cloud IP does not
 * answer, the client broadcasts hello once and reconnects to the device that
 * matches the did. The token never reaches a log line.
 */
class MiioClient(
    private val device: XiaomiStoredDevice,
    private val socket: MiioSocket = DatagramMiioSocket(),
    private val discovery: MiioDiscovery = MiioDiscovery(socket),
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val retries: Int = DEFAULT_RETRIES,
) : MiioControl {

    private val storedToken: ByteArray? =
        MiioCodec.tokenBytes(device.token)?.takeIf(MiioCodec::isUsableToken)
    private val knownDid: Long? = device.did.toLongOrNull()
    private var address: InetAddress? = device.ip
        .takeIf { it.isNotBlank() }
        ?.let { runCatching { InetAddress.getByName(it) }.getOrNull() }
    private var session: Session? = null
    private var nextRequestId = 0

    /** One request at a time: the stamp and the session are a shared sequence. */
    private val lock = Mutex()

    override suspend fun hello(): MiioResult<MiioHello> = lock.withLock {
        val session = ensureSession()
        return when (session) {
            is MiioResult.Ok -> MiioResult.Ok(
                MiioHello(
                    did = session.value.did,
                    stamp = session.value.stamp,
                    token = session.value.token,
                ),
            )
            is MiioResult.Unreachable -> session
            is MiioResult.TokenRejected -> session
            is MiioResult.MethodNotFound -> session
            is MiioResult.DeviceError -> session
            is MiioResult.ProtocolError -> session
        }
    }

    override suspend fun info(): MiioResult<MiioDeviceInfo> {
        val root = when (val reply = call(METHOD_INFO, buildJsonArray { })) {
            is MiioResult.Ok -> reply.value
            is MiioResult.Unreachable -> return reply
            is MiioResult.TokenRejected -> return reply
            is MiioResult.MethodNotFound -> return reply
            is MiioResult.DeviceError -> return reply
            is MiioResult.ProtocolError -> return reply
        }
        errorOf(root)?.let { return it }
        val result = root["result"] as? JsonObject ?: return MiioResult.ProtocolError("sin info")
        return MiioResult.Ok(
            MiioDeviceInfo(
                model = result.text("model"),
                firmware = result.text("fw_ver"),
                hardware = result.text("hw_ver"),
                mac = result.text("mac"),
            ),
        )
    }

    override suspend fun getProperties(
        keys: List<MiioPropertyKey>,
    ): MiioResult<List<MiioPropertyValue>> {
        if (keys.isEmpty()) return MiioResult.Ok(emptyList())
        val did = session?.did ?: knownDid ?: return MiioResult.Unreachable("falta el id")
        val params = buildJsonArray {
            for (key in keys) {
                add(buildJsonObject {
                    put("did", did.toString())
                    put("siid", key.siid)
                    put("piid", key.piid)
                })
            }
        }
        val root = when (val reply = call(METHOD_GET_PROPERTIES, params)) {
            is MiioResult.Ok -> reply.value
            is MiioResult.Unreachable -> return reply
            is MiioResult.TokenRejected -> return reply
            is MiioResult.MethodNotFound -> return reply
            is MiioResult.DeviceError -> return reply
            is MiioResult.ProtocolError -> return reply
        }
        errorOf(root)?.let { return it }
        return MiioResult.Ok(valuesOf(root))
    }

    override suspend fun setProperties(
        writes: List<MiioPropertyWrite>,
    ): MiioResult<List<MiioPropertyValue>> {
        if (writes.isEmpty()) return MiioResult.Ok(emptyList())
        val did = session?.did ?: knownDid ?: return MiioResult.Unreachable("falta el id")
        val params = buildJsonArray {
            for (write in writes) {
                add(buildJsonObject {
                    put("did", did.toString())
                    put("siid", write.siid)
                    put("piid", write.piid)
                    put("value", write.value)
                })
            }
        }
        val root = when (val reply = call(METHOD_SET_PROPERTIES, params)) {
            is MiioResult.Ok -> reply.value
            is MiioResult.Unreachable -> return reply
            is MiioResult.TokenRejected -> return reply
            is MiioResult.MethodNotFound -> return reply
            is MiioResult.DeviceError -> return reply
            is MiioResult.ProtocolError -> return reply
        }
        errorOf(root)?.let { return it }
        val values = valuesOf(root)
        val failure = values.firstOrNull { it.code != 0 }
        return if (failure != null) MiioResult.DeviceError(failure.code) else MiioResult.Ok(values)
    }

    override suspend fun action(call: MiioActionCall): MiioResult<Unit> {
        val did = session?.did ?: knownDid ?: return MiioResult.Unreachable("falta el id")
        val params = buildJsonArray {
            add(buildJsonObject {
                put("did", did.toString())
                put("siid", call.siid)
                put("aiid", call.aiid)
                if (call.input != null) {
                    put("in", if (call.input is JsonArray) call.input else buildJsonArray { add(call.input) })
                }
            })
        }
        val root = when (val reply = call(METHOD_ACTION, params)) {
            is MiioResult.Ok -> reply.value
            is MiioResult.Unreachable -> return reply
            is MiioResult.TokenRejected -> return reply
            is MiioResult.MethodNotFound -> return reply
            is MiioResult.DeviceError -> return reply
            is MiioResult.ProtocolError -> return reply
        }
        errorOf(root)?.let { return it }
        val result = root["result"]
        val code = when (result) {
            is JsonObject -> result["code"]?.jsonPrimitive?.intOrNull ?: 0
            is JsonArray -> result.firstOrNull()?.let { item ->
                (item as? JsonObject)?.get("code")?.jsonPrimitive?.intOrNull
            } ?: 0
            else -> 0
        }
        return if (code != 0) MiioResult.DeviceError(code) else MiioResult.Ok(Unit)
    }

    // --- transport ----------------------------------------------------------

    private suspend fun call(method: String, params: JsonArray): MiioResult<JsonObject> =
        lock.withLock { callLocked(method, params) }

    private suspend fun callLocked(method: String, params: JsonArray): MiioResult<JsonObject> {
        var last: MiioResult<JsonObject> = MiioResult.Unreachable()
        var attempt = 0
        while (attempt <= retries) {
            attempt++
            val session = when (val current = ensureSession()) {
                is MiioResult.Ok -> current.value
                is MiioResult.Unreachable -> {
                    last = current
                    continue
                }
                is MiioResult.TokenRejected -> return current
                is MiioResult.MethodNotFound -> return current
                is MiioResult.DeviceError -> return current
                is MiioResult.ProtocolError -> {
                    last = current
                    continue
                }
            }
            val token = session.token ?: return MiioResult.TokenRejected
            val target = address ?: return MiioResult.Unreachable("sin IP")
            nextRequestId = (nextRequestId + 1) % MAX_REQUEST_ID
            val body = buildJsonObject {
                put("id", nextRequestId)
                put("method", method)
                put("params", params)
            }
            val packet = MiioCodec.build(
                token = token,
                did = session.did,
                stamp = session.stampNow(clock()),
                json = body.toString(),
            )
            val reply = socket.exchange(target, PORT, packet, timeoutMs)
            if (reply == null) {
                XiaomiLog.info(TAG, "$method timeout attempt=$attempt")
                last = MiioResult.Unreachable()
                continue
            }
            when (val parsed = MiioCodec.parse(reply, token)) {
                MiioParse.ChecksumMismatch -> {
                    XiaomiLog.info(TAG, "$method checksum rejected")
                    last = MiioResult.TokenRejected
                    continue
                }
                is MiioParse.Malformed -> {
                    XiaomiLog.info(TAG, "$method malformed: ${parsed.reason}")
                    last = MiioResult.ProtocolError(parsed.reason)
                    continue
                }
                is MiioParse.Ok -> {
                    // The reply belongs to this session and this request: the
                    // did must be the one hello bound, and the JSON-RPC id must
                    // be the one just sent. An injected or replayed reply is a
                    // protocol error and never advances the stamp.
                    if (parsed.did != session.did) {
                        XiaomiLog.info(TAG, "$method reply did mismatch")
                        last = MiioResult.ProtocolError("respuesta de otro dispositivo")
                        continue
                    }
                    val root = runCatching {
                        JSON.parseToJsonElement(parsed.body) as? JsonObject
                    }.getOrNull() ?: return MiioResult.ProtocolError("json inválido")
                    val replyId = (root["id"] as? JsonPrimitive)?.intOrNull
                    if (replyId != nextRequestId) {
                        XiaomiLog.info(TAG, "$method reply id mismatch")
                        last = MiioResult.ProtocolError("respuesta de otra solicitud")
                        continue
                    }
                    this.session = Session(
                        did = session.did,
                        stamp = parsed.stamp,
                        atMillis = clock(),
                        token = token,
                    )
                    XiaomiLog.info(TAG, "$method ok")
                    return MiioResult.Ok(root)
                }
            }
        }
        return last
    }

    /**
     * Returns the current session, bootstrapping hello once. A device whose
     * cloud IP went stale is found again by broadcasting hello and matching the
     * did; the new address replaces the old one for the rest of the session.
     */
    private suspend fun ensureSession(): MiioResult<Session> {
        session?.let { return MiioResult.Ok(it) }
        val token = storedToken
        var target = address
        if (target != null) {
            when (val hello = helloOnce(target)) {
                is MiioResult.Ok -> return MiioResult.Ok(
                    session ?: Session(hello.value.did, hello.value.stamp, clock(), token),
                )
                is MiioResult.Unreachable -> Unit
                is MiioResult.ProtocolError -> Unit
                is MiioResult.TokenRejected -> return hello
                is MiioResult.MethodNotFound -> return hello
                is MiioResult.DeviceError -> return hello
            }
        }
        val rediscovered = rediscover() ?: return MiioResult.Unreachable("sin respuesta")
        target = rediscovered
        address = rediscovered
        when (val hello = helloOnce(target)) {
            is MiioResult.Ok -> return MiioResult.Ok(
                session ?: Session(hello.value.did, hello.value.stamp, clock(), token),
            )
            is MiioResult.Unreachable -> return hello
            is MiioResult.TokenRejected -> return hello
            is MiioResult.MethodNotFound -> return hello
            is MiioResult.DeviceError -> return hello
            is MiioResult.ProtocolError -> return hello
        }
    }

    private suspend fun helloOnce(target: InetAddress): MiioResult<MiioHello> {
        val reply = socket.exchange(target, PORT, MiioCodec.hello(), timeoutMs)
            ?: return MiioResult.Unreachable()
        val info = MiioCodec.parseHello(reply) ?: return MiioResult.ProtocolError("hello inválido")
        // hello binds the session to the identity the store already knows; a
        // different did is another device answering, never this one.
        val expectedDid = knownDid
        if (expectedDid != null && info.did != expectedDid) {
            XiaomiLog.info(TAG, "hello did mismatch")
            return MiioResult.ProtocolError("hello de otro dispositivo")
        }
        // A provisioned device keeps its stored token; only a tokenless
        // (unprovisioned) hello may hand one out.
        val token = storedToken ?: info.token
        session = Session(info.did, info.stamp, clock(), token)
        // The did and whether a token is known; never the token itself.
        XiaomiLog.info(TAG, "hello did=${info.did} token=${token != null}")
        return MiioResult.Ok(info.copy(token = token))
    }

    private suspend fun rediscover(): InetAddress? {
        val did = knownDid ?: return null
        val found = discovery.findByDid(did) ?: return null
        XiaomiLog.info(TAG, "rediscovered did=$did")
        return found.address
    }

    private fun errorOf(root: JsonObject): MiioResult<Nothing>? {
        val error = root["error"] as? JsonObject ?: return null
        val code = error["code"]?.jsonPrimitive?.intOrNull ?: 0
        return if (code == METHOD_NOT_FOUND_CODE) {
            MiioResult.MethodNotFound
        } else {
            MiioResult.DeviceError(code)
        }
    }

    private fun valuesOf(root: JsonObject): List<MiioPropertyValue> {
        val array = root["result"] as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val item = element as? JsonObject ?: return@mapNotNull null
            MiioPropertyValue(
                siid = item["siid"]?.jsonPrimitive?.intOrNull ?: 0,
                piid = item["piid"]?.jsonPrimitive?.intOrNull ?: 0,
                code = item["code"]?.jsonPrimitive?.intOrNull ?: 0,
                value = item["value"],
            )
        }
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    private data class Session(
        val did: Long,
        val stamp: Long,
        val atMillis: Long,
        val token: ByteArray?,
    ) {
        fun stampNow(now: Long): Long {
            val elapsed = ((now - atMillis).coerceAtLeast(0)) / 1000
            return (stamp + elapsed) and 0xFFFFFFFFL
        }
    }

    private companion object {
        const val TAG = "IduPiMiio"
        const val PORT = MiioCodec.PORT
        const val DEFAULT_TIMEOUT_MS = 2_000
        const val DEFAULT_RETRIES = 2
        const val MAX_REQUEST_ID = 10_000
        const val METHOD_NOT_FOUND_CODE = -32601
        const val METHOD_INFO = "miIO.info"
        const val METHOD_GET_PROPERTIES = "get_properties"
        const val METHOD_SET_PROPERTIES = "set_properties"
        const val METHOD_ACTION = "action"
        val JSON = Json { ignoreUnknownKeys = true }
    }
}
