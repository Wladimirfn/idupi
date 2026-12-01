package com.idupi.app.data.phone.offline

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Result of starting or stopping the built-in offline audio recorder. */
data class RecordingActionResult(
    val ok: Boolean,
    val message: String,
)

/**
 * Self-contained offline voice recorder powered by Android's [MediaRecorder].
 *
 * Saves AAC `.m4a` clips directly to `Music/IDUPI-Grabaciones` via Scoped
 * Storage (`MediaStore.Audio.Media`, API 29+) so recordings appear immediately
 * in the phone's file manager / music player with zero extra storage permissions
 * and zero internet required.
 */
object OfflineVoiceRecorder {

    private const val TAG = "IdupiVoiceRecorder"
    private const val FOLDER_NAME = "IDUPI-Grabaciones"
    private const val SAMPLE_RATE_HZ = 44_100
    private const val BIT_RATE_BPS = 96_000

    private val lock = Any()
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private var recorder: MediaRecorder? = null
    private var activeMediaUri: Uri? = null
    private var activePfd: ParcelFileDescriptor? = null
    private var activeFallbackFile: File? = null
    private var activeDisplayName: String = ""
    private var startedElapsedMs: Long = 0L

    fun start(context: Context): RecordingActionResult = synchronized(lock) {
        if (recorder != null) {
            return@synchronized RecordingActionResult(
                ok = true,
                message = "Ya hay una grabación en curso (${formatDuration(elapsedSecondsLocked())}). Di «corta la grabación» o toca el botón para detenerla.",
            )
        }
        val appContext = context.applicationContext
        val hasMic = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO,
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasMic) {
            return@synchronized RecordingActionResult(
                ok = false,
                message = "Falta permiso de micrófono para grabar audio. Concede el permiso en Ajustes y vuelve a intentarlo.",
            )
        }

        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val displayName = "IDUPI_$stamp.m4a"
        val created = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            MediaRecorder(appContext)
        } else {
            @Suppress("DEPRECATION")
            MediaRecorder()
        }

        var mediaUri: Uri? = null
        var pfd: ParcelFileDescriptor? = null
        var fallbackFile: File? = null
        try {
            created.setAudioSource(MediaRecorder.AudioSource.MIC)
            created.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            created.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            created.setAudioSamplingRate(SAMPLE_RATE_HZ)
            created.setAudioEncodingBitRate(BIT_RATE_BPS)

            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/mp4")
                put(MediaStore.Audio.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MUSIC}/$FOLDER_NAME")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            mediaUri = runCatching {
                resolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, values)
            }.getOrNull()
            pfd = mediaUri?.let { uri ->
                runCatching { resolver.openFileDescriptor(uri, "w") }.getOrNull()
            }

            if (pfd != null) {
                created.setOutputFile(pfd.fileDescriptor)
            } else {
                // Fallback inside app-private Music directory if MediaStore insert is unavailable.
                mediaUri?.let { uri -> runCatching { resolver.delete(uri, null, null) } }
                mediaUri = null
                val dir = File(appContext.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: appContext.filesDir, FOLDER_NAME)
                dir.mkdirs()
                fallbackFile = File(dir, displayName)
                created.setOutputFile(fallbackFile.absolutePath)
            }

            created.prepare()
            created.start()

            recorder = created
            activeMediaUri = mediaUri
            activePfd = pfd
            activeFallbackFile = fallbackFile
            activeDisplayName = displayName
            startedElapsedMs = SystemClock.elapsedRealtime()
            _isRecording.value = true
            Log.i(TAG, "offline audio recording started")
            RecordingActionResult(
                ok = true,
                message = "Grabación iniciada. Cuando quieras terminar, toca «Detener grabación» o escribe «corta la grabación».",
            )
        } catch (error: Throwable) {
            Log.w(TAG, "could not start recording: ${error.javaClass.simpleName}")
            runCatching { created.reset() }
            runCatching { created.release() }
            runCatching { pfd?.close() }
            mediaUri?.let { uri -> runCatching { appContext.contentResolver.delete(uri, null, null) } }
            fallbackFile?.let { file -> runCatching { file.delete() } }
            _isRecording.value = false
            RecordingActionResult(
                ok = false,
                message = "No se pudo iniciar el grabador (el micrófono puede estar en uso).",
            )
        }
    }

    fun stop(context: Context): RecordingActionResult = synchronized(lock) {
        val current = recorder
        if (current == null) {
            _isRecording.value = false
            return@synchronized RecordingActionResult(
                ok = false,
                message = "No hay ninguna grabación activa en este momento.",
            )
        }

        val appContext = context.applicationContext
        val durationSec = elapsedSecondsLocked()
        val mediaUri = activeMediaUri
        val pfd = activePfd
        val fallbackFile = activeFallbackFile
        val displayName = activeDisplayName

        recorder = null
        activeMediaUri = null
        activePfd = null
        activeFallbackFile = null
        activeDisplayName = ""
        startedElapsedMs = 0L
        _isRecording.value = false

        var stopSucceeded = true
        try {
            current.stop()
        } catch (error: Throwable) {
            // Very short (<500ms) recordings can throw RuntimeException on stop().
            Log.w(TAG, "recording stop failed: ${error.javaClass.simpleName}")
            stopSucceeded = false
        } finally {
            runCatching { current.reset() }
            runCatching { current.release() }
            runCatching { pfd?.close() }
        }

        if (!stopSucceeded) {
            mediaUri?.let { uri -> runCatching { appContext.contentResolver.delete(uri, null, null) } }
            fallbackFile?.let { file -> runCatching { file.delete() } }
            return@synchronized RecordingActionResult(
                ok = false,
                message = "La grabación era demasiado corta y se descartó.",
            )
        }

        if (mediaUri != null) {
            val updated = runCatching {
                val publish = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                appContext.contentResolver.update(mediaUri, publish, null, null)
            }.getOrDefault(0)
            if (updated <= 0) {
                Log.w(TAG, "offline audio recording failed to clear IS_PENDING (${durationSec}s)")
                return@synchronized RecordingActionResult(
                    ok = false,
                    message = "Grabación detenida, pero el sistema no pudo publicar el archivo en Música/$FOLDER_NAME.",
                )
            }
            Log.i(TAG, "offline audio recording saved (${durationSec}s)")
            RecordingActionResult(
                ok = true,
                message = "Grabación detenida y guardada (${formatDuration(durationSec)}) en Música/$FOLDER_NAME/$displayName.",
            )
        } else {
            Log.i(TAG, "offline audio recording saved to app storage (${durationSec}s)")
            RecordingActionResult(
                ok = true,
                message = "Grabación detenida y guardada (${formatDuration(durationSec)}) como $displayName.",
            )
        }
    }

    fun statusMessage(): String = synchronized(lock) {
        if (recorder != null) {
            "Grabación activa (${formatDuration(elapsedSecondsLocked())})."
        } else {
            "El grabador no está grabando ahora."
        }
    }

    private fun elapsedSecondsLocked(): Long {
        if (startedElapsedMs <= 0L) return 0L
        return ((SystemClock.elapsedRealtime() - startedElapsedMs) / 1_000L).coerceAtLeast(0L)
    }

    private fun formatDuration(seconds: Long): String {
        val mins = seconds / 60L
        val secs = seconds % 60L
        return String.format(Locale.US, "%02d:%02d", mins, secs)
    }
}
