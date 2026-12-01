package com.idupi.app.data.inbox.ai

import android.content.Context
import android.os.StatFs
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/** Outcome of a verified local `.litertlm` model download. */
sealed interface ModelDownloadOutcome {
    data class Success(val file: File) : ModelDownloadOutcome
    data class Failed(val message: String) : ModelDownloadOutcome
    data object Cancelled : ModelDownloadOutcome
}

/**
 * Manages app-private `.litertlm` model files in `noBackupFilesDir`, keeping
 * APK size tiny and excluding multi-hundred-MB weights from Android cloud backup.
 *
 * Downloads stream directly to `<model>.part` while computing SHA-256 on the fly
 * so corrupted or partial downloads can never be promoted or loaded into LiteRT.
 */
internal class LiteRtModelDownloader(
    private val context: Context,
) {
    private val modelsDir: File
        get() = File(context.noBackupFilesDir, MODELS_DIR_NAME).apply { mkdirs() }

    val cacheDir: File
        get() = File(context.cacheDir, CACHE_DIR_NAME).apply { mkdirs() }

    fun cacheDirFor(preset: OnDeviceAiModelPreset): File =
        File(cacheDir, preset.id).apply { mkdirs() }

    private val httpClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
            .build()
    }

    @Volatile
    private var activeCall: Call? = null

    fun modelFile(preset: OnDeviceAiModelPreset): File = File(modelsDir, preset.fileName)

    fun isDownloaded(preset: OnDeviceAiModelPreset): Boolean {
        val file = modelFile(preset)
        return file.isFile && file.length() == preset.expectedBytes
    }

    fun downloadedPresets(): Set<OnDeviceAiModelPreset> =
        OnDeviceAiModelPreset.entries.filterTo(mutableSetOf()) { isDownloaded(it) }

    fun deleteModel(preset: OnDeviceAiModelPreset): Boolean {
        val target = modelFile(preset)
        val part = partFile(preset)
        runCatching { part.delete() }
        clearCache(preset)
        return !target.exists() || target.delete()
    }

    fun clearCache(preset: OnDeviceAiModelPreset? = null) {
        runCatching {
            if (preset != null) {
                File(cacheDir, preset.id).deleteRecursively()
            } else {
                cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            }
        }
    }

    /** Removes leftover `.part` files left behind by a previous process kill. */
    fun cleanupOrphanPartFiles() {
        runCatching {
            modelsDir.listFiles()?.forEach { file ->
                if (file.isFile && file.name.endsWith(".part")) {
                    file.delete()
                }
            }
        }
    }

    fun cancelActiveDownload() {
        runCatching { activeCall?.cancel() }
    }

    suspend fun download(
        preset: OnDeviceAiModelPreset,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): ModelDownloadOutcome = withContext(Dispatchers.IO) {
        if (isDownloaded(preset)) {
            return@withContext ModelDownloadOutcome.Success(modelFile(preset))
        }

        val dir = modelsDir
        cleanupOrphanPartFiles()
        val freeBytes = runCatching { StatFs(dir.absolutePath).availableBytes }.getOrNull()
        if (freeBytes != null && !OnDeviceHardwarePolicy.hasEnoughStorage(freeBytes, preset)) {
            val neededMb = ((preset.expectedBytes + OnDeviceHardwarePolicy.STORAGE_HEADROOM_BYTES) / MB_BYTES).toInt()
            return@withContext ModelDownloadOutcome.Failed(
                "Espacio insuficiente: se necesitan al menos $neededMb MB libres.",
            )
        }

        val part = partFile(preset)
        val target = modelFile(preset)
        runCatching { part.delete() }

        val request = Request.Builder()
            .url(preset.downloadUrl)
            .header("User-Agent", "IDUPI-Android/2.24")
            .build()
        val call = httpClient.newCall(request)
        activeCall = call

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext ModelDownloadOutcome.Failed(
                        "No se pudo descargar el modelo (HTTP ${response.code}). Reintenta con Wi-Fi.",
                    )
                }
                val body = response.body ?: return@withContext ModelDownloadOutcome.Failed(
                    "Respuesta vacía al descargar el modelo.",
                )
                val totalBytes = body.contentLength().takeIf { it > 0L } ?: preset.expectedBytes
                val digest = MessageDigest.getInstance("SHA-256")
                val buffer = ByteArray(BUFFER_BYTES)
                var downloaded = 0L
                var lastEmitMillis = 0L

                onProgress(0L, totalBytes)
                body.byteStream().use { input ->
                    FileOutputStream(part).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            val now = System.currentTimeMillis()
                            if (now - lastEmitMillis >= PROGRESS_EMIT_MS || downloaded >= totalBytes) {
                                lastEmitMillis = now
                                onProgress(downloaded, totalBytes)
                            }
                        }
                        output.flush()
                        runCatching { output.fd.sync() }
                    }
                }

                currentCoroutineContext().ensureActive()
                val actualSha = digest.digest().toHexString()
                if (!actualSha.equals(preset.sha256, ignoreCase = true)) {
                    runCatching { part.delete() }
                    Log.w(TAG, "downloaded model checksum mismatch for ${preset.id}")
                    return@withContext ModelDownloadOutcome.Failed(
                        "La descarga llegó incompleta o corrupta. Vuelve a intentarlo con Wi-Fi.",
                    )
                }

                if (target.exists()) target.delete()
                if (!part.renameTo(target)) {
                    runCatching { part.delete() }
                    return@withContext ModelDownloadOutcome.Failed(
                        "No se pudo guardar el modelo en el almacenamiento interno.",
                    )
                }
                ModelDownloadOutcome.Success(target)
            }
        } catch (cancelled: CancellationException) {
            runCatching { part.delete() }
            throw cancelled
        } catch (error: IOException) {
            runCatching { part.delete() }
            if (call.isCanceled()) {
                ModelDownloadOutcome.Cancelled
            } else {
                Log.w(TAG, "model download IO failed: ${error.javaClass.simpleName}")
                ModelDownloadOutcome.Failed("Error de red al descargar el modelo. Reintenta con Wi-Fi.")
            }
        } catch (error: Throwable) {
            runCatching { part.delete() }
            Log.w(TAG, "model download failed: ${error.javaClass.simpleName}")
            ModelDownloadOutcome.Failed("No se pudo completar la descarga del modelo.")
        } finally {
            if (activeCall === call) activeCall = null
        }
    }

    private fun partFile(preset: OnDeviceAiModelPreset): File =
        File(modelsDir, "${preset.fileName}.part")

    private fun ByteArray.toHexString(): String = buildString(size * 2) {
        for (byte in this@toHexString) {
            val v = byte.toInt() and 0xFF
            append(HEX[v ushr 4])
            append(HEX[v and 0x0F])
        }
    }

    companion object {
        private const val TAG = "IdupiModelDownload"
        private const val MODELS_DIR_NAME = "on-device-ai"
        private const val CACHE_DIR_NAME = "litert-lm-cache"
        private const val BUFFER_BYTES = 64 * 1024
        private const val PROGRESS_EMIT_MS = 250L
        private const val MB_BYTES = 1024L * 1024L
        private const val HEX = "0123456789abcdef"
    }
}
