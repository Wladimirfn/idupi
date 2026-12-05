package com.idupi.app.data.phone.media

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * MediaStore side of `media list|pull` (presentations F1).
 *
 * Listing reads ids, display names, sizes and dates from the image collection,
 * filtered by the fixed WhatsApp folders or the camera roll. Pulling reads the
 * bytes of one id, capped at the same 20 MiB the server accepts, so a huge
 * file fails before it fills memory.
 */
class AndroidPhoneMedia(private val context: Context) {

    data class Image(
        val id: String,
        val name: String,
        val size: Long,
        val takenAt: String,
    )

    data class File(val id: String, val name: String, val bytes: ByteArray)

    sealed interface ListResult {
        data class Images(val images: kotlin.collections.List<Image>) : ListResult
        object MissingPermission : ListResult
    }

    suspend fun list(
        filter: PhoneMediaFilter,
        nowMillis: Long = System.currentTimeMillis(),
    ): ListResult = withContext(Dispatchers.IO) {
        if (!MediaPermissions.hasRead(context)) return@withContext ListResult.MissingPermission
        val query = PhoneMediaQuery.selectionFor(
            app = filter.app,
            sinceMinutes = filter.sinceMinutes,
            nowMillis = nowMillis,
        )
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.DATE_TAKEN,
            MediaStore.Images.Media.DATE_ADDED,
        )
        val images = mutableListOf<Image>()
        context.contentResolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            query.selection,
            query.selectionArgs.toTypedArray(),
            PhoneMediaQuery.limitedSortOrder(filter.limit),
        )?.use { cursor ->
            val idIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val takenIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_TAKEN)
            val addedIndex = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            while (cursor.moveToNext()) {
                val takenMs = cursor.getLong(takenIndex).takeIf { it > 0L }
                    ?: (cursor.getLong(addedIndex) * 1000L)
                images += Image(
                    id = cursor.getLong(idIndex).toString(),
                    name = cursor.getString(nameIndex) ?: "imagen",
                    size = cursor.getLong(sizeIndex),
                    takenAt = Instant.ofEpochMilli(takenMs).toString(),
                )
            }
        }
        ListResult.Images(images)
    }

    /**
     * Reads one image by id. Returns null when it disappeared; throws when the
     * file is larger than the cap, so the executor answers a fixed failure.
     */
    suspend fun read(id: String): File? = withContext(Dispatchers.IO) {
        if (!MediaPermissions.hasRead(context)) return@withContext null
        val numericId = id.toLongOrNull() ?: return@withContext null
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
        )
        val uri = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        var name = "imagen"
        var declaredSize = 0L
        val found = context.contentResolver.query(
            uri,
            projection,
            "${MediaStore.Images.Media._ID} = ?",
            arrayOf(numericId.toString()),
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use false
            name = cursor.getString(
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME),
            ) ?: "imagen"
            declaredSize = cursor.getLong(
                cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE),
            )
            true
        } ?: false
        if (!found) return@withContext null
        if (declaredSize > MAX_IMAGE_BYTES) {
            throw IllegalStateException("image is too large")
        }

        val stream = context.contentResolver.openInputStream(
            ContentUris.withAppendedId(uri, numericId),
        ) ?: return@withContext null
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        stream.use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                if (output.size().toLong() + read > MAX_IMAGE_BYTES) {
                    throw IllegalStateException("image is too large")
                }
                output.write(buffer, 0, read)
            }
        }
        val bytes = output.toByteArray()
        if (bytes.isEmpty()) return@withContext null
        File(id = id, name = name, bytes = bytes)
    }

    companion object {
        /** Same cap the server enforces on each upload. */
        const val MAX_IMAGE_BYTES = 20L * 1024 * 1024
    }
}
