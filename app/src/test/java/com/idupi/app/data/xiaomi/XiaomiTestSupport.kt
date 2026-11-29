package com.idupi.app.data.xiaomi

import com.idupi.app.data.xiaomi.cloud.XiaomiBinaryResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpResponse
import com.idupi.app.data.xiaomi.cloud.XiaomiHttpTransport
import java.security.MessageDigest
import java.util.Base64

/**
 * Fake HTTP transport and independent reference implementations for the Xiaomi
 * cloud tests. The reference crypto is written from the formulas in
 * `odd/research/xiaomi-account.md` with JDK primitives, never from the
 * production code, so a shared mistake cannot pass both sides.
 */
internal data class RecordedRequest(
    val method: String,
    val url: String,
    val query: List<Pair<String, String>>,
    val form: List<Pair<String, String>>?,
    val headers: Map<String, String>,
    val followRedirects: Boolean,
) {
    fun queryValue(name: String): String? = query.firstOrNull { it.first == name }?.second
    fun formValue(name: String): String? = form?.firstOrNull { it.first == name }?.second
}

internal class FakeXiaomiTransport(
    var handler: suspend (RecordedRequest) -> XiaomiHttpResponse = {
        throw AssertionError("Unexpected request: ${it.method} ${it.url}")
    },
    var bytesHandler: suspend (String) -> XiaomiBinaryResponse = {
        XiaomiBinaryResponse(404, ByteArray(0))
    },
) : XiaomiHttpTransport {

    val requests = mutableListOf<RecordedRequest>()
    val cookies = linkedMapOf<String, String>()
    var bytesRequests = mutableListOf<String>()

    override suspend fun get(
        url: String,
        query: List<Pair<String, String>>,
        headers: Map<String, String>,
        followRedirects: Boolean,
    ): XiaomiHttpResponse {
        val request = RecordedRequest("GET", url, query, null, headers, followRedirects)
        requests += request
        return handler(request)
    }

    override suspend fun getBytes(url: String, headers: Map<String, String>): XiaomiBinaryResponse {
        bytesRequests += url
        return bytesHandler(url)
    }

    override suspend fun post(
        url: String,
        query: List<Pair<String, String>>?,
        form: List<Pair<String, String>>?,
        headers: Map<String, String>,
        followRedirects: Boolean,
    ): XiaomiHttpResponse {
        val request = RecordedRequest("POST", url, query.orEmpty(), form, headers, followRedirects)
        requests += request
        return handler(request)
    }

    override fun cookie(name: String): String? = cookies[name]

    override fun setCookie(name: String, value: String) {
        cookies[name] = value
    }
}

internal object ReferenceCrypto {

    private val encoder = Base64.getEncoder()
    private val decoder = Base64.getDecoder()

    fun b64(bytes: ByteArray): String = encoder.encodeToString(bytes)
    fun unb64(value: String): ByteArray = decoder.decode(value.trim())

    fun sha1Base64(value: String): String =
        b64(MessageDigest.getInstance("SHA-1").digest(value.toByteArray()))

    fun sha256Base64(ssecurity: String, nonce: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(unb64(ssecurity))
        digest.update(unb64(nonce))
        return b64(digest.digest())
    }

    /** Textbook RC4 with the extractor's 1024-byte keystream drop. */
    fun rc4(key: ByteArray, data: ByteArray, drop: Int = 1024): ByteArray {
        val state = IntArray(256) { it }
        var j = 0
        for (i in 0 until 256) {
            j = (j + state[i] + (key[i % key.size].toInt() and 0xFF)) and 0xFF
            val swap = state[i]
            state[i] = state[j]
            state[j] = swap
        }
        val output = ByteArray(data.size)
        var i = 0
        j = 0
        for (n in 0 until drop + data.size) {
            i = (i + 1) and 0xFF
            j = (j + state[i]) and 0xFF
            val swap = state[i]
            state[i] = state[j]
            state[j] = swap
            val byte = state[(state[i] + state[j]) and 0xFF]
            if (n >= drop) output[n - drop] = (data[n - drop].toInt() xor byte).toByte()
        }
        return output
    }

    fun encryptParam(signedNonce: String, plain: String): String =
        b64(rc4(unb64(signedNonce), plain.toByteArray()))

    fun decryptParam(signedNonce: String, encrypted: String): String =
        String(rc4(unb64(signedNonce), unb64(encrypted)))

    /**
     * Encrypts a JSON result the way Xiaomi's encrypted endpoints do: the whole
     * body is base64 of RC4 ciphertext for the request's signed nonce.
     */
    fun apiResponse(request: RecordedRequest, json: String): XiaomiHttpResponse {
        val ssecurity = requireNotNull(request.queryValue("ssecurity"))
        val nonce = requireNotNull(request.queryValue("_nonce"))
        val signedNonce = sha256Base64(ssecurity, nonce)
        return XiaomiHttpResponse(200, encryptParam(signedNonce, json), emptyMap())
    }
}
