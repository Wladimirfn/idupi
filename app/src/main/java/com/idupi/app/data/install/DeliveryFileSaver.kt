package com.idupi.app.data.install

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.idupi.app.domain.model.DeliveryInfo
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.withContext

/**
 * A save that could not complete. [message] is user-facing and already neutral
 * Spanish; the deliveries row shows it verbatim.
 */
class DeliveryFileSaveException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Saves one non-APK delivery to the phone (deliveries-everything T2).
 *
 * The interface keeps [com.idupi.app.viewmodel.DeliveriesViewModel] testable on
 * the JVM; the production implementation streams into MediaStore. The returned
 * string is the content URI the rest of the app opens/shares.
 */
interface DeliveryFileSaver {

    /**
     * Streams [delivery] into Downloads/IDUPI, verifies SHA-256 and size, and
     * returns the content URI. Throws [DeliveryFileSaveException] on any
     * failure; no partial row is left behind.
     */
    suspend fun save(delivery: DeliveryInfo, onProgress: (Long) -> Unit): String
}

/**
 * [DeliveryFileSaver] over `MediaStore.Downloads` (API 29+).
 *
 * The row is inserted with `IS_PENDING=1`, so a half-written file is invisible
 * to other apps; the row is published only after verification. A checksum or
 * size mismatch deletes the row instead of leaving a broken file in Downloads.
 * MediaStore owns unique display names when one already exists.
 */
class MediaStoreDeliveryFileSaver(
    private val context: Context,
    private val download: (String) -> Flow<ByteArray>,
    private val resolver: ContentResolver = context.contentResolver,
) : DeliveryFileSaver {

    override suspend fun save(delivery: DeliveryInfo, onProgress: (Long) -> Unit): String {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            throw DeliveryFileSaveException("Guardar archivos necesita Android 10 o superior.")
        }
        return withContext(Dispatchers.IO) { saveToDownloads(delivery, onProgress) }
    }

    private suspend fun saveToDownloads(
        delivery: DeliveryInfo,
        onProgress: (Long) -> Unit,
    ): String {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName(delivery))
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                delivery.mimeType.takeIf { it.isNotBlank() } ?: FALLBACK_MIME,
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, RELATIVE_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = runCatching { resolver.insert(collection, values) }.getOrNull()
            ?: throw DeliveryFileSaveException("No se pudo crear el archivo en Descargas.")

        var completed = false
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var written = 0L
            resolver.openOutputStream(uri)?.use { out ->
                download(delivery.id).collect { chunk ->
                    out.write(chunk)
                    digest.update(chunk)
                    written += chunk.size
                    onProgress(written)
                }
                out.flush()
            } ?: throw DeliveryFileSaveException("No se pudo escribir el archivo.")

            val actualSha256 = digest.digest().toHex()
            if (!actualSha256.equals(delivery.sha256, ignoreCase = true)) {
                throw DeliveryFileSaveException(
                    "El archivo descargado está dañado (SHA-256 no coincide)."
                )
            }
            if (delivery.size > 0L && written != delivery.size) {
                throw DeliveryFileSaveException("La descarga del archivo quedó incompleta.")
            }

            val publish = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, publish, null, null)
            completed = true
            return uri.toString()
        } catch (e: Exception) {
            // A pending row is invisible to other apps but still occupies
            // storage; verification failed, so it must go.
            if (!completed) runCatching { resolver.delete(uri, null, null) }
            if (e is DeliveryFileSaveException || e is CancellationException) throw e
            throw DeliveryFileSaveException(
                "No se pudo guardar el archivo: ${e.localizedMessage}",
                e,
            )
        }
    }

    private fun displayName(delivery: DeliveryInfo): String =
        delivery.name.trim()
            .replace('/', '_')
            .replace('\\', '_')
            .ifBlank { "entrega_${delivery.id}" }

    private fun ByteArray.toHex(): String = joinToString("") { byte -> "%02x".format(byte) }

    private companion object {
        val RELATIVE_PATH = Environment.DIRECTORY_DOWNLOADS + "/IDUPI/"
        const val FALLBACK_MIME = "application/octet-stream"
    }
}
