package com.idupi.app.data.lan.care

import android.content.Context
import android.os.Build
import com.idupi.app.data.phone.shell.AdbCredentials
import com.idupi.app.data.phone.shell.AdbKeyStore
import com.idupi.app.data.phone.shell.PairingCode
import com.idupi.app.data.phone.shell.ShellCommands
import com.idupi.app.data.phone.shell.ShellOutputParser
import com.idupi.app.data.phone.shell.ShellResult
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.PrivateKey
import java.security.cert.Certificate
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * libadb client for a TV on the LAN (home-control T6).
 *
 * The phone bridge has its own singleton manager on loopback; this client keeps
 * one separate connection per target, uses the same persisted IDUPI adb key and
 * never touches the phone manager. Pairing uses the TV's Wireless debugging
 * code on its pairing port; connect uses the connect port (or 5555). The code
 * is never logged.
 */
class TvAdbClient(context: Context) {

    private val appContext = context.applicationContext
    private val keyStore = AdbKeyStore(appContext)
    private val managers = ConcurrentHashMap<String, TargetManager>()
    private val workers: ExecutorService = Executors.newCachedThreadPool { runnable ->
        Thread(runnable, "idupi-tv-adb").apply { isDaemon = true }
    }

    suspend fun pair(
        deviceId: String,
        host: String,
        pairingPort: Int,
        code: String,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            require(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                "La vinculación adb necesita Android 11 o superior."
            }
            require(AdbTargets.parseHost(host) != null) { "Host adb inválido." }
            require(pairingPort in 1..65535) { "Puerto de vinculación inválido." }
            require(PairingCode.isValid(code)) {
                "El código de vinculación son seis dígitos."
            }
            val manager = managerFor(deviceId, host)
            blocking(PAIR_TIMEOUT_MS, "adb pair") {
                if (!manager.pair(host, pairingPort, code)) {
                    throw IOException("La TV rechazó la vinculación adb.")
                }
            }
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    suspend fun connect(deviceId: String, host: String, port: Int): Result<Unit> =
        withContext(Dispatchers.IO) {
            try {
                require(AdbTargets.parsePort(port) != null) { "Puerto adb inválido." }
                val manager = managerFor(deviceId, host)
                blocking(CONNECT_TIMEOUT_MS, "adb connect") {
                    if (!manager.isConnected) manager.connect(port)
                    if (!manager.isConnected) {
                        throw IOException("La TV no aceptó la conexión adb en el puerto $port.")
                    }
                }
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            }
        }

    suspend fun exec(
        deviceId: String,
        host: String,
        port: Int,
        command: String,
        timeoutMs: Long = EXEC_TIMEOUT_MS,
    ): Result<ShellResult> = withContext(Dispatchers.IO) {
        try {
            require(command.isNotBlank()) { "Comando adb vacío." }
            val manager = managerFor(deviceId, host)
            if (!manager.isConnected) {
                blocking(CONNECT_TIMEOUT_MS, "adb connect") {
                    manager.connect(port)
                    if (!manager.isConnected) {
                        throw IOException("La TV no aceptó la conexión adb.")
                    }
                }
            }
            val streamRef = AtomicReference<AdbStream?>(null)
            val raw = blocking(
                timeoutMs = timeoutMs,
                label = "adb shell",
                onTimeout = { streamRef.get()?.let { runCatching { it.close() } } },
            ) {
                val stream = manager.openStream("shell:${ShellCommands.withExitStatus(command)}")
                streamRef.set(stream)
                try {
                    readCapped(stream)
                } finally {
                    streamRef.set(null)
                    runCatching { stream.close() }
                }
            }
            Result.success(ShellOutputParser.parse(raw))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    fun close(deviceId: String) {
        managers.remove(deviceId)?.let { manager -> runCatching { manager.close() } }
    }

    private fun managerFor(deviceId: String, host: String): TargetManager {
        val current = managers[deviceId]
        if (current != null && current.host == host) return current
        current?.let { manager ->
            managers.remove(deviceId, manager)
            runCatching { manager.close() }
        }
        return TargetManager(appContext, host).also { managers[deviceId] = it }
    }

    /** Reads until the exit marker or the cap, so a chatty command cannot hang. */
    private fun readCapped(stream: AdbStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER)
        while (true) {
            val read = try {
                stream.read(buffer, 0, buffer.size)
            } catch (_: IOException) {
                if (stream.isClosed) break
                throw IOException("La TV cortó el comando adb.")
            }
            if (read < 0) break
            output.write(buffer, 0, read)
            val text = output.toString(Charsets.UTF_8.name())
            if (ShellOutputParser.isComplete(text)) break
            if (output.size() > CareOutput.MAX_CHARS + READ_BUFFER) break
        }
        return output.toString(Charsets.UTF_8.name())
    }

    private fun <T> blocking(
        timeoutMs: Long,
        label: String,
        onTimeout: () -> Unit = {},
        block: () -> T,
    ): T {
        val future = workers.submit(Callable { block() })
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (timeout: TimeoutException) {
            future.cancel(true)
            runCatching { onTimeout() }
            throw IOException("«$label» tardó demasiado.")
        } catch (interrupted: InterruptedException) {
            future.cancel(true)
            Thread.currentThread().interrupt()
            throw IOException("«$label» se interrumpió.")
        } catch (error: ExecutionException) {
            throw (error.cause as? IOException)
                ?: IOException(error.cause?.message ?: "«$label» falló.", error.cause)
        }
    }

    private class TargetManager(
        context: Context,
        val host: String,
    ) : AbsAdbConnectionManager() {

        private val keyStore = AdbKeyStore(context)

        @Volatile
        private var credentials: AdbCredentials? = null

        init {
            setApi(Build.VERSION.SDK_INT)
            setHostAddress(host)
            setTimeout(CONNECT_TIMEOUT_MS / 1000, TimeUnit.SECONDS)
        }

        override fun getPrivateKey(): PrivateKey = credentials().privateKey

        override fun getCertificate(): Certificate = credentials().certificate

        override fun getDeviceName(): String = "IDUPI"

        override fun close() {
            runCatching { disconnect() }
        }

        private fun credentials(): AdbCredentials {
            credentials?.let { return it }
            synchronized(this) {
                credentials?.let { return it }
                return keyStore.loadOrCreate().also { credentials = it }
            }
        }
    }

    private companion object {
        const val PAIR_TIMEOUT_MS = 20_000L
        const val CONNECT_TIMEOUT_MS = 15_000L
        const val EXEC_TIMEOUT_MS = 15_000L
        const val READ_BUFFER = 2048
    }
}
