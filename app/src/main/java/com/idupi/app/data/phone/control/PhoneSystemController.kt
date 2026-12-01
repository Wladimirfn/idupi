package com.idupi.app.data.phone.control

import android.app.SearchManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.AlarmClock
import android.provider.MediaStore
import android.view.KeyEvent
import com.idupi.app.data.phone.shell.BridgeResult
import com.idupi.app.data.phone.shell.BridgeUnavailableException
import com.idupi.app.data.phone.shell.ShellBridgeAvailability
import com.idupi.app.data.phone.shell.ShellBridgeClient
import com.idupi.app.data.phone.shell.ShellBridgeRecovery
import com.idupi.app.data.phone.shell.ShellBridgeRecoveryPolicy
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.roundToInt

/**
 * Pure validation rules for direct `system` commands, shared between
 * [CommandParser] and JVM unit tests. Mirrors `idupi-server/lib/phone-store.mjs`.
 */
object PhoneSystemRules {
    const val MAX_URL_CHARS = 2048
    const val MAX_LABEL_CHARS = 80
    const val MAX_MEDIA_QUERY_CHARS = 120
    const val MIN_TIMER_SECONDS = 1
    const val MAX_TIMER_SECONDS = 86_400

    val VOLUME_STREAMS = setOf("media", "ring", "alarm", "notification", "call")
    val VOLUME_KEYWORDS = setOf("up", "down", "mute", "unmute")
    val TORCH_VALUES = setOf("on", "off", "toggle")
    val RINGER_VALUES = setOf("normal", "vibrate", "silent")
    val MEDIA_VALUES = setOf("play", "pause", "play_pause", "next", "previous", "stop")
    val TOGGLE_VALUES = setOf("on", "off")
    val DARK_MODE_VALUES = setOf("on", "off", "auto")
    val DND_VALUES = setOf("on", "off", "priority", "alarms")

    private val SAFE_URL_PREFIXES = listOf("https://", "http://", "geo:", "mailto:")
    private val ALARM_TIME = Regex("^([01]?[0-9]|2[0-3]):([0-5][0-9])$")

    fun parseAlarmTime(raw: String?): Pair<Int, Int>? {
        val match = raw?.let(ALARM_TIME::matchEntire) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        return hour to minute
    }

    fun isSafeOpenUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank() || raw.length > MAX_URL_CHARS) return false
        if (raw.any { it.isWhitespace() || it.isISOControl() }) return false
        val lower = raw.lowercase(java.util.Locale.ROOT)
        val matchedPrefix = SAFE_URL_PREFIXES.firstOrNull { lower.startsWith(it) } ?: return false
        return raw.length > matchedPrefix.length
    }

    fun parsePercent(raw: String?): Int? {
        if (raw.isNullOrEmpty() || raw.length > 3 || !raw.all(Char::isDigit)) return null
        val value = raw.toIntOrNull() ?: return null
        return value.takeIf { it in 0..100 }
    }

    fun parseTimerSeconds(raw: String?): Int? {
        if (raw.isNullOrEmpty() || raw.length > 6 || !raw.all(Char::isDigit)) return null
        val value = raw.toIntOrNull() ?: return null
        return value.takeIf { it in MIN_TIMER_SECONDS..MAX_TIMER_SECONDS }
    }

    /** Returns null when valid, or a short Spanish validation error. */
    fun validate(
        action: SystemAction,
        value: String?,
        stream: String?,
        label: String?,
    ): String? {
        if (label != null &&
            action != SystemAction.ALARM &&
            action != SystemAction.TIMER &&
            action != SystemAction.MEDIA_SEARCH
        ) {
            return "argumento no permitido"
        }
        if (label != null && label.length > MAX_LABEL_CHARS) {
            return "label demasiado largo"
        }
        if (stream != null && action != SystemAction.VOLUME) {
            return "argumento no permitido"
        }
        return when (action) {
            SystemAction.STATE -> if (value != null) "argumento no permitido" else null
            SystemAction.TORCH -> if (value in TORCH_VALUES) null else "valor de linterna inválido"
            SystemAction.VOLUME -> {
                if (stream !in VOLUME_STREAMS) return "canal de volumen inválido"
                if (value in VOLUME_KEYWORDS || parsePercent(value) != null) null
                else "valor de volumen inválido"
            }
            SystemAction.RINGER -> if (value in RINGER_VALUES) null else "modo de timbre inválido"
            SystemAction.MEDIA -> if (value in MEDIA_VALUES) null else "acción multimedia inválida"
            SystemAction.MEDIA_SEARCH -> {
                val query = value?.trim().orEmpty()
                if (query.isNotEmpty() && query.length <= MAX_MEDIA_QUERY_CHARS) null
                else "consulta de música inválida"
            }
            SystemAction.OPEN_URL -> if (isSafeOpenUrl(value)) null else "url inválida o no permitida"
            SystemAction.ALARM -> if (parseAlarmTime(value) != null) null else "hora de alarma inválida (usa HH:MM)"
            SystemAction.TIMER -> if (parseTimerSeconds(value) != null) null else "duración de temporizador inválida"
            SystemAction.WIFI,
            SystemAction.BLUETOOTH,
            SystemAction.POWER_SAVER,
            SystemAction.ROTATION,
            -> if (value in TOGGLE_VALUES) null else "valor inválido (usa on u off)"
            SystemAction.DARK_MODE -> if (value in DARK_MODE_VALUES) null else "valor inválido (usa on, off o auto)"
            SystemAction.DND -> if (value in DND_VALUES) null else "valor inválido (usa on, off, priority o alarms)"
            SystemAction.BRIGHTNESS -> if (value == "auto" || parsePercent(value) != null) null
            else "brillo inválido (usa 0..100 o auto)"
        }
    }
}

/**
 * Executes direct native Android + typed shell-helper device controls so the
 * phone agent performs hardware toggles, volume, media, alarms, timers, and
 * deep links in one fast step without tapping Quick Settings or Settings UI.
 */
internal class PhoneSystemController(
    private val context: Context,
    private val shellBridge: ShellBridgeClient,
) {
    private val appContext = context.applicationContext
    private val torchLock = Any()
    private val torchEnabled = AtomicReference<Boolean?>(null)
    private val firstTorchEvent = CompletableDeferred<Boolean>()
    @Volatile
    private var torchCameraId: String? = null
    @Volatile
    private var torchCallbackRegistered = false

    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            if (torchCameraId == null || cameraId == torchCameraId) {
                torchEnabled.set(enabled)
                firstTorchEvent.complete(enabled)
            }
        }
    }

    suspend fun execute(command: PhoneCommand.SystemControl): CommandOutcome {
        return when (command.action) {
            SystemAction.STATE -> readState()
            SystemAction.TORCH -> setTorch(command.value.orEmpty())
            SystemAction.VOLUME -> setVolume(command.stream.orEmpty(), command.value.orEmpty())
            SystemAction.RINGER -> setRinger(command.value.orEmpty())
            SystemAction.MEDIA -> dispatchMedia(command.value.orEmpty())
            SystemAction.MEDIA_SEARCH -> searchMedia(command.value.orEmpty(), command.label)
            SystemAction.OPEN_URL -> openUrl(command.value.orEmpty())
            SystemAction.ALARM -> setAlarm(command.value.orEmpty(), command.label)
            SystemAction.TIMER -> setTimer(command.value.orEmpty(), command.label)
            SystemAction.WIFI,
            SystemAction.BLUETOOTH,
            SystemAction.BRIGHTNESS,
            SystemAction.DND,
            SystemAction.POWER_SAVER,
            SystemAction.ROTATION,
            SystemAction.DARK_MODE,
            -> setShellSystem(command.action.wire, command.value.orEmpty())
        }
    }

    private suspend fun readState(): CommandOutcome {
        ensureTorchCallback()
        if (torchEnabled.get() == null) {
            withTimeoutOrNull(180L) { firstTorchEvent.await() }
        }
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val lines = mutableListOf<String>()
        val torch = when (torchEnabled.get()) {
            true -> "on"
            false -> "off"
            null -> if (resolveFlashCameraId() != null) "unknown" else "unavailable"
        }
        lines += "torch\t$torch"
        if (audio != null) {
            lines += "volumeMedia\t${volumePercent(audio, AudioManager.STREAM_MUSIC)}%"
            lines += "volumeRing\t${volumePercent(audio, AudioManager.STREAM_RING)}%"
            lines += "volumeAlarm\t${volumePercent(audio, AudioManager.STREAM_ALARM)}%"
            val ringer = when (audio.ringerMode) {
                AudioManager.RINGER_MODE_SILENT -> "silent"
                AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
                else -> "normal"
            }
            lines += "ringer\t$ringer"
        }
        val shellResult = executeBridgeSystemState()
        val bridge = shellResult.getOrNull()
        if (bridge != null && bridge.ok && bridge.text.isNotBlank()) {
            lines += bridge.text.lines().filter { it.isNotBlank() }
        } else {
            lines += "shellBridge\tunavailable"
        }
        return CommandOutcome.success(buildJsonObject {
            put("text", lines.joinToString("\n"))
        })
    }

    private suspend fun setTorch(mode: String): CommandOutcome {
        val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            ?: return CommandOutcome.failure("No se pudo acceder a la cámara para la linterna.")
        ensureTorchCallback()
        if (mode == "toggle" && torchEnabled.get() == null) {
            withTimeoutOrNull(180L) { firstTorchEvent.await() }
        }
        val cameraId = resolveFlashCameraId()
            ?: return CommandOutcome.failure("Este teléfono no expone linterna trasera.")
        val targetOn = when (mode) {
            "on" -> true
            "off" -> false
            "toggle" -> !(torchEnabled.get() ?: false)
            else -> return CommandOutcome.failure("valor de linterna inválido")
        }
        return try {
            manager.setTorchMode(cameraId, targetOn)
            torchEnabled.set(targetOn)
            CommandOutcome.success(buildJsonObject {
                put("text", if (targetOn) "Linterna encendida." else "Linterna apagada.")
                put("torch", targetOn)
            })
        } catch (error: Exception) {
            CommandOutcome.failure("No se pudo cambiar la linterna (${error.javaClass.simpleName}).")
        }
    }

    private fun setVolume(streamWire: String, value: String): CommandOutcome {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return CommandOutcome.failure("No se pudo acceder al audio del teléfono.")
        val stream = when (streamWire) {
            "media" -> AudioManager.STREAM_MUSIC
            "ring" -> AudioManager.STREAM_RING
            "alarm" -> AudioManager.STREAM_ALARM
            "notification" -> AudioManager.STREAM_NOTIFICATION
            "call" -> AudioManager.STREAM_VOICE_CALL
            else -> return CommandOutcome.failure("canal de volumen inválido")
        }
        val label = when (streamWire) {
            "media" -> "multimedia"
            "ring" -> "llamadas/timbre"
            "alarm" -> "alarma"
            "notification" -> "notificaciones"
            else -> "voz en llamada"
        }
        return try {
            when (value) {
                "up" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
                "down" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
                "mute" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
                "unmute" -> audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
                else -> {
                    val pct = PhoneSystemRules.parsePercent(value)
                        ?: return CommandOutcome.failure("valor de volumen inválido")
                    val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
                    val target = ((pct * max) / 100f).roundToInt().coerceIn(0, max)
                    audio.setStreamVolume(stream, target, AudioManager.FLAG_SHOW_UI)
                }
            }
            val actualPct = volumePercent(audio, stream)
            CommandOutcome.success(buildJsonObject {
                put("text", "Volumen de $label: $actualPct%.")
                put("percent", actualPct)
            })
        } catch (_: SecurityException) {
            CommandOutcome.failure("No molestar impide cambiar ese volumen ahora.")
        }
    }

    private fun setRinger(mode: String): CommandOutcome {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return CommandOutcome.failure("No se pudo acceder al audio del teléfono.")
        val target = when (mode) {
            "normal" -> AudioManager.RINGER_MODE_NORMAL
            "vibrate" -> AudioManager.RINGER_MODE_VIBRATE
            "silent" -> AudioManager.RINGER_MODE_SILENT
            else -> return CommandOutcome.failure("modo de timbre inválido")
        }
        return try {
            audio.ringerMode = target
            val text = when (mode) {
                "normal" -> "Timbre en modo sonido normal."
                "vibrate" -> "Teléfono en modo vibración."
                else -> "Teléfono en modo silencio."
            }
            CommandOutcome.success(buildJsonObject { put("text", text) })
        } catch (_: SecurityException) {
            CommandOutcome.failure("Android requiere permiso de No molestar para pasar a silencio total.")
        }
    }

    private fun dispatchMedia(action: String): CommandOutcome {
        val audio = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return CommandOutcome.failure("No se pudo acceder al control multimedia.")
        val keyCode = when (action) {
            "play" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "play_pause" -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
            "next" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            "stop" -> KeyEvent.KEYCODE_MEDIA_STOP
            else -> return CommandOutcome.failure("acción multimedia inválida")
        }
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
        val text = when (action) {
            "play" -> "Reproducción iniciada."
            "pause" -> "Reproducción pausada."
            "play_pause" -> "Reproducción alternada."
            "next" -> "Siguiente pista."
            "previous" -> "Pista anterior."
            else -> "Reproducción detenida."
        }
        return CommandOutcome.success(buildJsonObject { put("text", text) })
    }

    private fun searchMedia(rawQuery: String, appHint: String?): CommandOutcome {
        val query = rawQuery.trim().take(PhoneSystemRules.MAX_MEDIA_QUERY_CHARS)
        if (query.isEmpty()) return CommandOutcome.failure("consulta de música inválida")

        val hintLower = appHint?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
        val explicitPackage = when {
            hintLower.contains("spotify") -> "com.spotify.music"
            hintLower.contains("youtube music") || hintLower == "yt music" -> "com.google.android.apps.youtube.music"
            hintLower.contains("youtube") -> "com.google.android.youtube"
            hintLower.contains("samsung") -> "com.sec.android.app.music"
            hintLower.contains("apple") -> "com.apple.android.music"
            else -> null
        }

        fun buildIntent(pkg: String?): Intent =
            Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH).apply {
                putExtra(SearchManager.QUERY, query)
                putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*")
                if (pkg != null) setPackage(pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }

        val pm = appContext.packageManager
        val candidates = buildList {
            if (explicitPackage != null) add(explicitPackage)
            add(null)
            add("com.spotify.music")
            add("com.google.android.apps.youtube.music")
            add("com.sec.android.app.music")
        }.distinct()

        for (pkg in candidates) {
            val intent = buildIntent(pkg)
            if (pkg != null && intent.resolveActivity(pm) == null) continue
            try {
                appContext.startActivity(intent)
                val suffix = appHint?.trim()?.takeIf { it.isNotEmpty() }?.let { " en $it" }.orEmpty()
                return CommandOutcome.success(
                    buildJsonObject {
                        put("text", "Buscando «$query»$suffix en el reproductor.")
                    },
                )
            } catch (_: ActivityNotFoundException) {
                continue
            } catch (_: SecurityException) {
                continue
            }
        }
        return CommandOutcome.failure("No se encontró un reproductor de música compatible instalado.")
    }

    private fun openUrl(url: String): CommandOutcome {
        if (!PhoneSystemRules.isSafeOpenUrl(url)) {
            return CommandOutcome.failure("url inválida o no permitida")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(intent)
            CommandOutcome.success(buildJsonObject { put("text", "Enlace abierto.") })
        } catch (_: ActivityNotFoundException) {
            CommandOutcome.failure("No hay una app instalada para abrir ese enlace.")
        }
    }

    private fun setAlarm(hhmm: String, label: String?): CommandOutcome {
        val (hour, minute) = PhoneSystemRules.parseAlarmTime(hhmm)
            ?: return CommandOutcome.failure("hora de alarma inválida")
        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(intent)
            val formatted = "%02d:%02d".format(hour, minute)
            val suffix = label?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            CommandOutcome.success(buildJsonObject { put("text", "Alarma programada a las $formatted$suffix.") })
        } catch (_: ActivityNotFoundException) {
            CommandOutcome.failure("No hay una app de reloj compatible para crear alarmas.")
        }
    }

    private fun setTimer(rawSeconds: String, label: String?): CommandOutcome {
        val seconds = PhoneSystemRules.parseTimerSeconds(rawSeconds)
            ?: return CommandOutcome.failure("duración de temporizador inválida")
        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            if (!label.isNullOrBlank()) putExtra(AlarmClock.EXTRA_MESSAGE, label.trim())
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            appContext.startActivity(intent)
            val durationText = formatDuration(seconds)
            val suffix = label?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            CommandOutcome.success(buildJsonObject { put("text", "Temporizador iniciado: $durationText$suffix.") })
        } catch (_: ActivityNotFoundException) {
            CommandOutcome.failure("No hay una app de reloj compatible para crear temporizadores.")
        }
    }

    private suspend fun setShellSystem(target: String, value: String): CommandOutcome {
        val first = shellBridge.systemSet(target, value)
        val result = if (!ShellBridgeAvailability.isUnavailable(first)) {
            first
        } else {
            val recovery = ShellBridgeRecovery.recover(appContext, trigger = "command")
            when (val decision = ShellBridgeRecoveryPolicy.retryDecision(recovery, alreadyRetried = false)) {
                ShellBridgeRecoveryPolicy.RetryDecision.RetryOnce -> {
                    val retried = shellBridge.systemSet(target, value)
                    if (ShellBridgeAvailability.isUnavailable(retried)) {
                        Result.failure(BridgeUnavailableException(ShellBridgeRecoveryPolicy.RETRY_FAILED_MESSAGE))
                    } else {
                        retried
                    }
                }
                is ShellBridgeRecoveryPolicy.RetryDecision.Fail ->
                    Result.failure(BridgeUnavailableException(decision.message))
            }
        }
        return result.fold(
            onSuccess = { bridge ->
                if (!bridge.ok) CommandOutcome.failure(bridge.text.ifBlank { "No se pudo cambiar el ajuste." })
                else CommandOutcome.success(buildJsonObject {
                    put("text", bridge.text)
                    bridge.path?.let { put("path", it) }
                })
            },
            onFailure = { error ->
                CommandOutcome.failure(error.message?.takeIf { it.isNotBlank() } ?: "puente no disponible")
            },
        )
    }

    private suspend fun executeBridgeSystemState(): Result<BridgeResult> {
        val first = shellBridge.systemState()
        if (!ShellBridgeAvailability.isUnavailable(first)) return first
        val recovery = ShellBridgeRecovery.recover(appContext, trigger = "command")
        return when (val decision = ShellBridgeRecoveryPolicy.retryDecision(recovery, alreadyRetried = false)) {
            ShellBridgeRecoveryPolicy.RetryDecision.RetryOnce -> shellBridge.systemState()
            is ShellBridgeRecoveryPolicy.RetryDecision.Fail ->
                Result.failure(BridgeUnavailableException(decision.message))
        }
    }

    private fun ensureTorchCallback() {
        synchronized(torchLock) {
            if (torchCallbackRegistered) return
            val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            resolveFlashCameraId()
            runCatching {
                manager.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
                torchCallbackRegistered = true
            }
        }
    }

    fun destroy() {
        synchronized(torchLock) {
            if (!torchCallbackRegistered) return
            val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return
            runCatching { manager.unregisterTorchCallback(torchCallback) }
            torchCallbackRegistered = false
        }
    }

    private fun resolveFlashCameraId(): String? {
        torchCameraId?.let { return it }
        val manager = appContext.getSystemService(Context.CAMERA_SERVICE) as? CameraManager ?: return null
        val ids = runCatching { manager.cameraIdList }.getOrNull().orEmpty()
        var fallback: String? = null
        for (id in ids) {
            val chars = runCatching { manager.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val hasFlash = chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            if (!hasFlash) continue
            val facing = chars.get(CameraCharacteristics.LENS_FACING)
            if (facing == CameraCharacteristics.LENS_FACING_BACK) {
                torchCameraId = id
                return id
            }
            if (fallback == null) fallback = id
        }
        torchCameraId = fallback
        return fallback
    }

    private fun volumePercent(audio: AudioManager, stream: Int): Int {
        val max = audio.getStreamMaxVolume(stream).coerceAtLeast(1)
        val current = audio.getStreamVolume(stream).coerceIn(0, max)
        return ((current * 100f) / max).roundToInt().coerceIn(0, 100)
    }

    private fun formatDuration(totalSeconds: Int): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return buildList {
            if (hours > 0) add("${hours} h")
            if (minutes > 0) add("${minutes} min")
            if (seconds > 0 || isEmpty()) add("${seconds} s")
        }.joinToString(" ")
    }
}
