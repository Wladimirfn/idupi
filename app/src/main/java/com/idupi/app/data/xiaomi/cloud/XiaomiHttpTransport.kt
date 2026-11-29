package com.idupi.app.data.xiaomi.cloud

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class XiaomiHttpResponse(
    val code: Int,
    val body: String,
    val headers: Map<String, String>,
)

data class XiaomiBinaryResponse(
    val code: Int,
    val bytes: ByteArray,
)

/**
 * Minimal HTTP surface used by the cloud client and the login state machine.
 * Production uses [OkHttpXiaomiTransport]; tests replace it with a fake.
 */
interface XiaomiHttpTransport {

    suspend fun get(
        url: String,
        query: List<Pair<String, String>> = emptyList(),
        headers: Map<String, String> = emptyMap(),
        followRedirects: Boolean = true,
    ): XiaomiHttpResponse

    suspend fun getBytes(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): XiaomiBinaryResponse

    suspend fun post(
        url: String,
        query: List<Pair<String, String>>? = null,
        form: List<Pair<String, String>>? = null,
        headers: Map<String, String> = emptyMap(),
        followRedirects: Boolean = true,
    ): XiaomiHttpResponse

    /** Session cookie set by the login redirects, for example serviceToken. */
    fun cookie(name: String): String?

    /**
     * Injects a cookie the WebView already obtained (T8): passToken, userId and
     * deviceId go into the one-attempt jar before the serviceLogin call.
     */
    fun setCookie(name: String, value: String)
}

/**
 * OkHttp transport with a cookie jar scoped to one login attempt, mirroring the
 * extractor's `requests.Session`. The jar is never shared between accounts.
 */
class OkHttpXiaomiTransport(
    client: OkHttpClient = defaultClient(),
) : XiaomiHttpTransport {

    private val jar = SessionCookieJar()
    private val http = client.newBuilder().cookieJar(jar).build()

    override suspend fun get(
        url: String,
        query: List<Pair<String, String>>,
        headers: Map<String, String>,
        followRedirects: Boolean,
    ): XiaomiHttpResponse {
        val request = requestBuilder(url, query, headers).get().build()
        val raw = execute(request, followRedirects)
        return XiaomiHttpResponse(raw.code, raw.bytes.toString(Charsets.UTF_8), raw.headers)
    }

    override suspend fun getBytes(url: String, headers: Map<String, String>): XiaomiBinaryResponse {
        val request = requestBuilder(url, emptyList(), headers).get().build()
        val raw = execute(request, followRedirects = true)
        return XiaomiBinaryResponse(raw.code, raw.bytes)
    }

    override suspend fun post(
        url: String,
        query: List<Pair<String, String>>?,
        form: List<Pair<String, String>>?,
        headers: Map<String, String>,
        followRedirects: Boolean,
    ): XiaomiHttpResponse {
        val body = if (form == null) {
            FormBody.Builder().build()
        } else {
            FormBody.Builder().apply {
                for ((name, value) in form) add(name, value)
            }.build()
        }
        val request = requestBuilder(url, query.orEmpty(), headers)
            .post(body)
            .build()
        val raw = execute(request, followRedirects)
        return XiaomiHttpResponse(raw.code, raw.bytes.toString(Charsets.UTF_8), raw.headers)
    }

    override fun cookie(name: String): String? = jar.value(name)

    override fun setCookie(name: String, value: String) = jar.set(name, value)

    private fun requestBuilder(
        url: String,
        query: List<Pair<String, String>>,
        headers: Map<String, String>,
    ): Request.Builder {
        val httpUrl = url.toHttpUrl().newBuilder().apply {
            for ((name, value) in query) addQueryParameter(name, value)
        }.build()
        val builder = Request.Builder().url(httpUrl)
        for ((name, value) in headers) builder.header(name, value)
        return builder
    }

    private suspend fun execute(initial: Request, followRedirects: Boolean): RawResponse {
        var request = initial
        var hops = 0
        while (true) {
            val raw = await(request)
            if (followRedirects && raw.code in 300..399) {
                val location = raw.header("Location")
                val next = location?.let { request.url.resolve(it) }
                if (next != null && hops < MAX_REDIRECTS) {
                    request = request.newBuilder().url(next).get().build()
                    hops += 1
                    continue
                }
            }
            return raw
        }
    }

    private suspend fun await(request: Request): RawResponse = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : okhttp3.Callback {
            override fun onFailure(call: okhttp3.Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWithException(e)
            }

            override fun onResponse(call: okhttp3.Call, response: Response) {
                response.use {
                    val headers = response.headers.names().associateWith { name ->
                        response.header(name).orEmpty()
                    }
                    val body = runCatching { response.body?.bytes() ?: ByteArray(0) }
                    if (body.isSuccess) {
                        if (continuation.isActive) {
                            continuation.resume(
                                RawResponse(response.code, headers, body.getOrDefault(ByteArray(0))),
                            )
                        }
                    } else if (continuation.isActive) {
                        continuation.resumeWithException(
                            body.exceptionOrNull() ?: IOException("Unreadable response body"),
                        )
                    }
                }
            }
        })
    }

    private data class RawResponse(
        val code: Int,
        val headers: Map<String, String>,
        val bytes: ByteArray,
    ) {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
    }

    /**
     * One account per jar: name-keyed cookies, which is enough for the
     * xiaomi.com and sts.api.io.mi.com hops of a single login. Values are kept
     * as strings so the WebView's passToken/userId can seed the same jar.
     */
    private class SessionCookieJar : CookieJar {
        private val cookies = linkedMapOf<String, String>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (cookie in cookies) this.cookies[cookie.name] = cookie.value
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> = cookies.map { (name, value) ->
            Cookie.Builder()
                .name(name)
                .value(value)
                .domain(COOKIE_DOMAIN)
                .path("/")
                .build()
        }

        fun value(name: String): String? = cookies[name]

        fun set(name: String, value: String) {
            cookies[name] = value
        }

        private companion object {
            const val COOKIE_DOMAIN = "account.xiaomi.com"
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 8

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(40, TimeUnit.SECONDS)
            .callTimeout(45, TimeUnit.SECONDS)
            .build()
    }
}
