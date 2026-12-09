package com.idupi.app.data.phone.shell

import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.idupi.app.data.edition.EditionFeatures
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The helper provider could not be reached, refused the caller, or timed out. */
class BridgeUnavailableException(
    message: String = "puente no disponible",
    cause: Throwable? = null,
) : Exception(message, cause)

/** Whether the helper instrumentation currently holds the shell identity. */
data class BridgeStatus(val active: Boolean)

/** One helper response: owner-facing text plus the execution path. */
data class BridgeResult(
    val ok: Boolean,
    val text: String,
    val path: String? = null,
    val freeBefore: Long? = null,
    val freeAfter: Long? = null,
)

/**
 * Client for `content://com.idupi.shell.bridge` (phone-shell T4).
 *
 * Every call runs off the main thread with a hard deadline: a Binder call that
 * blocks past it is abandoned so the accessibility worker never hangs. A
 * missing provider, a signature refusal or a timeout all map to "puente no
 * disponible".
 */
class ShellBridgeClient private constructor(private val appContext: Context) {

    private val resolver = appContext.contentResolver
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "idupi-bridge").apply { isDaemon = true }
    }

    suspend fun status(): Result<BridgeStatus> = resultOf {
        val bundle = call(BRIDGE_URI, METHOD_STATUS, null, null, STATUS_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        BridgeStatus(active = bundle.getBoolean(EXTRA_ACTIVE, false))
    }

    suspend fun execute(operation: ShellOperation): Result<BridgeResult> = resultOf {
        val extras = Bundle().apply {
            putString(EXTRA_ACTION, operation.wireAction())
            operation.packageName()?.let { putString(EXTRA_PACKAGE, it) }
            operation.mode()?.let { putString(EXTRA_MODE, it.wire) }
            operation.topic()?.let { putString(EXTRA_TOPIC, it.wire) }
            (operation as? ShellOperation.FreeRam)?.let {
                putStringArrayList(EXTRA_PACKAGES, ArrayList(it.packages))
            }
            operation.bucket()?.let { putString(EXTRA_BUCKET, it.wire) }
        }
        val aggregate = operation is ShellOperation.TrimCaches
        val uninstall = operation is ShellOperation.Uninstall
        val bundle = call(
            BRIDGE_URI,
            METHOD_SHELL,
            null,
            extras,
            when {
                aggregate -> TRIM_TIMEOUT_MS
                uninstall -> UNINSTALL_TIMEOUT_MS
                else -> DEFAULT_TIMEOUT_MS
            },
        ) ?: throw BridgeUnavailableException()
        bundle.toResult()
    }

    suspend fun kickAccessibility(): Result<BridgeResult> = resultOf {
        val bundle = call(BRIDGE_URI, METHOD_KICK, null, null, KICK_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        bundle.toResult()
    }

    /** Reads live system toggles (wifi, bluetooth, brightness, dnd, power-saver, rotation, dark-mode). */
    suspend fun systemState(): Result<BridgeResult> = resultOf {
        val extras = Bundle().apply {
            putString(EXTRA_ACTION, ACTION_SYSTEM_STATE)
        }
        val bundle = call(BRIDGE_URI, METHOD_SHELL, null, extras, DEFAULT_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        bundle.toResult()
    }

    /** Applies one validated system toggle via the typed helper allowlist. */
    suspend fun systemSet(target: String, value: String): Result<BridgeResult> = resultOf {
        val extras = Bundle().apply {
            putString(EXTRA_ACTION, ACTION_SYSTEM_SET)
            putString(EXTRA_SYSTEM_TARGET, target)
            putString(EXTRA_SYSTEM_VALUE, value)
        }
        val bundle = call(BRIDGE_URI, METHOD_SHELL, null, extras, DEFAULT_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        bundle.toResult()
    }

    /**
     * Lists another app's notification channels through the helper (T7a).
     *
     * The helper answers one TAB line per channel, or an empty text when the
     * package has none; a malformed answer fails the result instead of
     * returning a half-parsed list.
     */
    suspend fun channels(packageName: String): Result<ChannelListResult> = resultOf {
        val extras = Bundle().apply {
            putString(EXTRA_ACTION, ACTION_CHANNELS)
            putString(EXTRA_PACKAGE, packageName)
        }
        val bundle = call(BRIDGE_URI, METHOD_SHELL, null, extras, DEFAULT_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        bundle.toChannelListResult()
    }

    /**
     * Changes one channel's importance through the helper (T7a). The result
     * carries the importance the system read back, not the requested one.
     */
    suspend fun setChannelImportance(
        packageName: String,
        channelId: String,
        importance: Int,
    ): Result<ChannelImportanceResult> = resultOf {
        val extras = Bundle().apply {
            putString(EXTRA_ACTION, ACTION_CHANNEL_IMPORTANCE)
            putString(EXTRA_PACKAGE, packageName)
            putString(EXTRA_CHANNEL_ID, channelId)
            putInt(EXTRA_IMPORTANCE, importance)
        }
        val bundle = call(BRIDGE_URI, METHOD_SHELL, null, extras, DEFAULT_TIMEOUT_MS)
            ?: throw BridgeUnavailableException()
        bundle.toChannelImportanceResult()
    }

    private fun Bundle.toChannelListResult(): ChannelListResult {
        val ok = getBoolean(EXTRA_OK, false)
        val text = getString(EXTRA_TEXT).orEmpty()
        val path = getString(EXTRA_PATH)
        if (!ok) {
            return ChannelListResult(ok = false, channels = emptyList(), text = text, path = path)
        }
        return when (val parsed = NotificationChannelOutput.parseChannels(text)) {
            is ChannelListParse.Parsed ->
                ChannelListResult(ok = true, channels = parsed.channels, text = text, path = path)
            is ChannelListParse.Invalid -> ChannelListResult(
                ok = false,
                channels = emptyList(),
                text = MALFORMED_RESPONSE,
                path = path,
            )
        }
    }

    private fun Bundle.toChannelImportanceResult(): ChannelImportanceResult {
        val ok = getBoolean(EXTRA_OK, false)
        val text = getString(EXTRA_TEXT).orEmpty()
        val path = getString(EXTRA_PATH)
        if (!ok) {
            return ChannelImportanceResult(ok = false, importance = null, text = text, path = path)
        }
        val importance = NotificationChannelOutput.parseImportance(text)
            ?: return ChannelImportanceResult(
                ok = false,
                importance = null,
                text = MALFORMED_RESPONSE,
                path = path,
            )
        return ChannelImportanceResult(ok = true, importance = importance, text = text, path = path)
    }

    private fun Bundle.toResult(): BridgeResult {
        val ok = getBoolean(EXTRA_OK, false)
        val text = getString(EXTRA_TEXT)?.takeIf { it.isNotBlank() }
            ?: if (ok) "Listo." else "No se pudo ejecutar."
        return BridgeResult(
            ok = ok,
            text = text,
            path = getString(EXTRA_PATH),
            freeBefore = longOrNull(EXTRA_FREE_BEFORE),
            freeAfter = longOrNull(EXTRA_FREE_AFTER),
        )
    }

    private fun Bundle.longOrNull(key: String): Long? =
        if (containsKey(key)) getLong(key) else null

    private suspend fun call(
        uri: Uri,
        method: String,
        arg: String?,
        extras: Bundle?,
        timeoutMs: Long,
    ): Bundle? = withContext(Dispatchers.IO) {
        // Settings saved by the personal edition must not reach the helper.
        if (!EditionFeatures.phoneShell) throw BridgeUnavailableException()
        val future = workers.submit(Callable { resolver.call(uri, method, arg, extras) })
        try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            future.cancel(true)
            throw BridgeUnavailableException()
        } catch (e: ExecutionException) {
            throw BridgeUnavailableException(cause = e.cause ?: e)
        } catch (e: InterruptedException) {
            future.cancel(true)
            throw CancellationException("bridge call was cancelled").apply { initCause(e) }
        }
    }

    private suspend fun <T> resultOf(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(if (e is BridgeUnavailableException) e else BridgeUnavailableException(cause = e))
    }

    companion object {
        private val BRIDGE_URI: Uri = Uri.parse("content://com.idupi.shell.bridge")

        private const val METHOD_STATUS = "status"
        private const val METHOD_SHELL = "shell"
        private const val METHOD_KICK = "kick-accessibility"

        private const val ACTION_CHANNELS = "channels"
        private const val ACTION_CHANNEL_IMPORTANCE = "channel-importance"
        private const val ACTION_SYSTEM_STATE = "system-state"
        private const val ACTION_SYSTEM_SET = "system-set"

        private const val EXTRA_ACTION = "action"
        private const val EXTRA_PACKAGE = "package"
        private const val EXTRA_MODE = "mode"
        private const val EXTRA_TOPIC = "topic"
        private const val EXTRA_CHANNEL_ID = "channelId"
        private const val EXTRA_IMPORTANCE = "importance"
        private const val EXTRA_PACKAGES = "packages"
        private const val EXTRA_BUCKET = "bucket"
        private const val EXTRA_SYSTEM_TARGET = "systemTarget"
        private const val EXTRA_SYSTEM_VALUE = "systemValue"

        private const val EXTRA_OK = "ok"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_PATH = "path"
        private const val EXTRA_ACTIVE = "active"
        private const val EXTRA_FREE_BEFORE = "freeBefore"
        private const val EXTRA_FREE_AFTER = "freeAfter"

        private const val STATUS_TIMEOUT_MS = 10_000L
        private const val DEFAULT_TIMEOUT_MS = 20_000L
        private const val UNINSTALL_TIMEOUT_MS = 60_000L
        private const val TRIM_TIMEOUT_MS = 70_000L
        private const val KICK_TIMEOUT_MS = 10_000L

        private const val MALFORMED_RESPONSE = "Respuesta inválida del ayudante."

        private val LOCK = Any()

        @Volatile
        private var instance: ShellBridgeClient? = null

        fun get(context: Context): ShellBridgeClient {
            instance?.let { return it }
            synchronized(LOCK) {
                instance?.let { return it }
                return ShellBridgeClient(context.applicationContext).also { instance = it }
            }
        }
    }
}
