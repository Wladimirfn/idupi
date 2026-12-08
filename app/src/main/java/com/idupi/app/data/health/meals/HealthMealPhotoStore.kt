package com.idupi.app.data.health.meals

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

/**
 * App-private photo storage for the food log (task D2). Every image is
 * downscaled so its longest side is at most [MAX_PX] and saved as a JPEG; the
 * original never leaves the temporary cache. Paths are never logged.
 */
class HealthMealPhotoStore(private val context: Context) {

    /** Copies a gallery URI into the private store; null on any failure. */
    fun importFromUri(uri: Uri): String? {
        val temp = File(cacheDir(), "import_${UUID.randomUUID()}.img")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(temp).use { output -> input.copyTo(output) }
            } ?: return null
            saveDownscaled(temp)
        } catch (error: Exception) {
            Log.w(TAG, "photo import failed: ${error.javaClass.simpleName}")
            null
        } finally {
            temp.delete()
        }
    }

    /** Imports a freshly captured camera file (already in the cache). */
    fun importFromFile(source: File): String? {
        return try {
            if (!source.exists()) return null
            saveDownscaled(source)
        } catch (error: Exception) {
            Log.w(TAG, "camera photo import failed: ${error.javaClass.simpleName}")
            null
        } finally {
            source.delete()
        }
    }

    /** Directory the camera writes into, shared with the FileProvider. */
    fun cameraDir(): File = File(context.filesDir, CAMERA_DIR).also { it.mkdirs() }

    fun newCameraFile(): File = File(cameraDir(), "meal_${UUID.randomUUID()}.jpg")

    /** Deletes a stored photo when its entry goes away. */
    fun delete(path: String?) {
        if (path.isNullOrBlank()) return
        runCatching {
            val file = File(path)
            val root = File(context.filesDir, DIR).canonicalPath
            if (file.canonicalPath.startsWith(root)) file.delete()
        }
    }

    private fun saveDownscaled(source: File): String? {
        val bitmap = decode(source) ?: return null
        return try {
            val dir = File(context.filesDir, DIR).also { it.mkdirs() }
            val target = File(dir, "meal_${UUID.randomUUID()}.jpg")
            FileOutputStream(target).use { output ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, output)
            }
            target.absolutePath
        } finally {
            bitmap.recycle()
        }
    }

    private fun decode(source: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(source.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_PX ||
            bounds.outHeight / (sample * 2) >= MAX_PX
        ) {
            sample *= 2
        }
        val bitmap = BitmapFactory.decodeFile(
            source.path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null

        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled = if (longest > MAX_PX) {
            val ratio = MAX_PX.toFloat() / longest.toFloat()
            Bitmap.createScaledBitmap(
                bitmap,
                (bitmap.width * ratio).toInt().coerceAtLeast(1),
                (bitmap.height * ratio).toInt().coerceAtLeast(1),
                true,
            ).also { if (it !== bitmap) bitmap.recycle() }
        } else {
            bitmap
        }
        return rotate(scaled, source)
    }

    @Suppress("DEPRECATION")
    private fun rotate(bitmap: Bitmap, source: File): Bitmap {
        val orientation = runCatching {
            ExifInterface(source).getAttributeInt(
                ExifInterface.TAG_ORIENTATION,
                ExifInterface.ORIENTATION_NORMAL,
            )
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                .also { rotated -> if (rotated !== bitmap) bitmap.recycle() }
        } catch (error: Exception) {
            bitmap
        }
    }

    private fun cacheDir(): File = File(context.cacheDir, CAMERA_DIR).also { it.mkdirs() }

    private companion object {
        const val TAG = "HealthMealPhoto"
        const val MAX_PX = 1280
        const val QUALITY = 85
        const val DIR = "meals"
        const val CAMERA_DIR = "meal_cache"
    }
}
