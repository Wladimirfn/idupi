package com.idupi.app.data.xiaomi.miio

import android.content.Context
import com.idupi.app.data.xiaomi.cloud.XiaomiLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/** Minimal HTTP surface for the public spec site; tests replace it. */
interface MiotHttp {
    suspend fun get(url: String): String?
}

/** OkHttp implementation; any transport failure reads as null (offline). */
class OkHttpMiotHttp(
    private val client: OkHttpClient = defaultClient(),
) : MiotHttp {

    override suspend fun get(url: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            client.newCall(Request.Builder().url(url).get().build()).execute().use { response ->
                if (!response.isSuccessful) return@use null
                response.body?.string()
            }
        }.getOrNull()
    }

    private companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * Download and cache of the public MiOT spec (research §3).
 *
 * The released list resolves `model -> latest URN`, and the per-URN instance
 * JSON is cached in `filesDir/miot-spec` for [CACHE_TTL_MS]. Inside the TTL
 * nothing touches the network; past it a failed refresh still serves the cached
 * document, so an offline phone keeps rendering the controls it already knows.
 * When the device reports a siid/piid the spec does not describe, the caller
 * passes `force = true` to refetch once.
 */
class MiotSpecRepository(
    private val cacheDir: File,
    private val http: MiotHttp = OkHttpMiotHttp(),
    private val clock: () -> Long = System::currentTimeMillis,
) {

    constructor(
        context: Context,
        http: MiotHttp = OkHttpMiotHttp(),
        clock: () -> Long = System::currentTimeMillis,
    ) : this(File(context.filesDir, DIRECTORY), http, clock)

    /**
     * The instance document for [model], from cache or the network.
     * [force] refetches the instance even when the cache is fresh.
     */
    suspend fun instance(model: String, force: Boolean = false): MiotInstanceDoc? {
        val urn = urn(model) ?: return null
        val file = urnFile(urn)
        if (!force && isFresh(file)) {
            readDoc(file)?.let { return it }
        }
        val fetched = fetch(INSTANCE_URL + urn)
        if (fetched != null) {
            val doc = runCatching { MiotSpecJson.decode(fetched) }.getOrNull()
            if (doc != null) {
                write(file, fetched)
                return doc
            }
        }
        return readDoc(file)
    }

    /** The instance document only if it is already on disk; never network. */
    fun cached(model: String): MiotInstanceDoc? {
        val urn = cachedUrn(model) ?: return null
        return readDoc(urnFile(urn))
    }

    /** The released URN for [model], from the model map, the list cache or the network. */
    suspend fun urn(model: String): String? {
        cachedUrn(model)?.let { return it }
        val listFile = File(cacheDir, LIST_FILE)
        if (isFresh(listFile)) {
            resolveFromList(model, listFile.readText())?.let { return it }
        }
        val fetched = fetch(LIST_URL)
        if (fetched != null) {
            write(File(cacheDir, LIST_FILE), fetched)
            resolveFromList(model, fetched)?.let { return it }
        }
        if (listFile.isFile) {
            return resolveFromList(model, listFile.readText())
        }
        return null
    }

    // --- list cache ---------------------------------------------------------

    /**
     * The model map has no TTL: a released URN does not change, and keeping it
     * lets `cached()` and an offline phone resolve a model without the list.
     */
    private fun cachedUrn(model: String): String? {
        val file = File(cacheDir, MODELS_FILE)
        if (!file.isFile) return null
        val cache = runCatching {
            MODELS_JSON.decodeFromString<ModelCache>(file.readText())
        }.getOrNull() ?: return null
        return cache.models[model]
    }

    private suspend fun resolveFromList(model: String, text: String): String? {
        val list = runCatching { MiotSpecJson.decodeList(text) }.getOrNull() ?: return null
        val hit = list.instances.firstOrNull { it.model == model && it.type.isNotBlank() } ?: return null
        rememberModel(model, hit.type)
        return hit.type
    }

    private suspend fun rememberModel(model: String, urn: String) = withContext(Dispatchers.IO) {
        runCatching {
            val file = File(cacheDir, MODELS_FILE)
            val current = if (file.isFile) {
                runCatching {
                    MODELS_JSON.decodeFromString<ModelCache>(file.readText())
                }.getOrNull()
            } else {
                null
            } ?: ModelCache()
            if (current.models[model] == urn) return@runCatching
            mkdirs()
            file.writeText(
                MODELS_JSON.encodeToString(current.copy(models = current.models + (model to urn))),
            )
        }
    }

    // --- documents ----------------------------------------------------------

    private suspend fun fetch(url: String): String? {
        val body = http.get(url)
        if (body == null) {
            XiaomiLog.info(TAG, "spec offline url=${url.substringBefore('?')}")
        }
        return body
    }

    private suspend fun write(file: File, text: String) = withContext(Dispatchers.IO) {
        runCatching {
            mkdirs()
            file.writeText(text)
        }
    }

    private fun mkdirs() {
        if (!cacheDir.isDirectory) cacheDir.mkdirs()
    }

    private fun readDoc(file: File): MiotInstanceDoc? {
        if (!file.isFile) return null
        return runCatching { MiotSpecJson.decode(file.readText()) }.getOrNull()
    }

    /**
     * Fresh inside the TTL. A file newer than the clock counts as fresh: a
     * phone whose clock was reset must not lose an already-downloaded spec.
     */
    private fun isFresh(file: File): Boolean =
        file.isFile && clock() - file.lastModified() <= CACHE_TTL_MS

    private fun urnFile(urn: String): File = File(cacheDir, "urn-" + sha1(urn) + ".json")

    private fun sha1(value: String): String =
        MessageDigest.getInstance("SHA-1").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }

    @Serializable
    private data class ModelCache(
        val models: Map<String, String> = emptyMap(),
    )

    companion object {
        /** Specs change rarely; a month keeps the phone off the network. */
        const val CACHE_TTL_MS: Long = 30L * 24 * 60 * 60 * 1000
        const val LIST_URL = "https://miot-spec.org/miot-spec-v2/instances?status=released"
        const val INSTANCE_URL = "https://miot-spec.org/miot-spec-v2/instance?type="
        private const val DIRECTORY = "miot-spec"
        private const val LIST_FILE = "instances.json"
        private const val MODELS_FILE = "models.json"
        private const val TAG = "IduPiMiio"
        private val MODELS_JSON = Json { ignoreUnknownKeys = true }
    }
}
