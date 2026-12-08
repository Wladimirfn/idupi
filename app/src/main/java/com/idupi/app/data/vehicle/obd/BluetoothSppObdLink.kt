package com.idupi.app.data.vehicle.obd

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.delay

/**
 * Bluetooth classic SPP transport for an ELM327.
 *
 * Secure RFCOMM is tried first, then insecure RFCOMM, then the hidden
 * `createRfcommSocket(1)` fallback; the flavor that worked is remembered per
 * MAC. Bluetooth classic has no read timeout, so reads poll `available()` in
 * short slices up to the deadline. `close()` is safe from another thread and
 * cancels a blocked read.
 */
@SuppressLint("MissingPermission")
class BluetoothSppObdLink(
    private val device: BluetoothDevice,
    private val preferences: SharedPreferences,
) : ObdLink {

    private enum class Flavor { SECURE, INSECURE, CHANNEL_1 }

    private var socket: BluetoothSocket? = null

    @Volatile
    private var closed = false

    @Volatile
    private var lastCloseAtMillis = 0L

    override suspend fun open() {
        closed = false
        val sinceClose = SystemClock.elapsedRealtime() - lastCloseAtMillis
        if (lastCloseAtMillis > 0L && sinceClose < REOPEN_GAP_MS) {
            delay(REOPEN_GAP_MS - sinceClose)
        }

        val remembered = preferences.getString(flavorKey(), null)
            ?.let { stored -> runCatching { Flavor.valueOf(stored) }.getOrNull() }
        val order = (listOfNotNull(remembered) + Flavor.values().toList()).distinct()

        var lastError: Throwable? = null
        for (flavor in order) {
            val candidate = runCatching { createSocket(flavor) }.getOrNull()
            if (candidate == null) {
                lastError = IOException("could not create $flavor socket")
                continue
            }
            val connected = runCatching { candidate.connect() }.isSuccess
            if (connected) {
                socket = candidate
                preferences.edit().putString(flavorKey(), flavor.name).apply()
                return
            }
            runCatching { candidate.close() }
            lastError = IOException("$flavor socket refused")
        }
        throw IOException("no SPP socket for ${device.address}", lastError)
    }

    override fun write(command: String) {
        val output = socket?.outputStream ?: throw IOException("OBD link is closed")
        output.write((command + "\r").toByteArray(Charsets.US_ASCII))
        output.flush()
    }

    override fun readUntilPrompt(deadlineMs: Long): String? {
        val input = socket?.inputStream ?: return null
        val builder = StringBuilder()
        val deadline = SystemClock.elapsedRealtime() + deadlineMs
        val buffer = ByteArray(256)

        while (!closed && SystemClock.elapsedRealtime() < deadline) {
            val available = runCatching { input.available() }
                .getOrElse { return builder.toString().ifEmpty { null } }
            if (available > 0) {
                val read = runCatching { input.read(buffer, 0, minOf(available, buffer.size)) }
                    .getOrElse { return builder.toString().ifEmpty { null } }
                if (read <= 0) break
                builder.append(String(buffer, 0, read, Charsets.US_ASCII))
                if (builder.contains('>')) break
            } else {
                runCatching { Thread.sleep(READ_POLL_MS) }
            }
        }
        return builder.toString().ifEmpty { null }
    }

    override fun close() {
        closed = true
        runCatching { socket?.close() }
        socket = null
        lastCloseAtMillis = SystemClock.elapsedRealtime()
    }

    private fun createSocket(flavor: Flavor): BluetoothSocket = when (flavor) {
        Flavor.SECURE -> device.createRfcommSocketToServiceRecord(SPP_UUID)
        Flavor.INSECURE -> device.createInsecureRfcommSocketToServiceRecord(SPP_UUID)
        Flavor.CHANNEL_1 -> {
            val method = device.javaClass.getMethod(
                "createRfcommSocket",
                Int::class.javaPrimitiveType,
            )
            method.invoke(device, 1) as BluetoothSocket
        }
    }

    private fun flavorKey(): String = "flavor:" + device.address

    companion object {
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        const val PREFS_NAME = "iducar-obd"
        private const val REOPEN_GAP_MS = 1_200L
        private const val READ_POLL_MS = 10L
    }
}

fun interface ObdLinkFactory {
    fun create(address: String): ObdLink
}

/** Creates a [BluetoothSppObdLink] for a bonded MAC. */
class BluetoothObdLinkFactory(context: Context) : ObdLinkFactory {

    private val appContext = context.applicationContext

    override fun create(address: String): ObdLink {
        val manager = appContext.getSystemService(BluetoothManager::class.java)
            ?: throw IOException("Bluetooth is not available")
        val device = manager.adapter?.getRemoteDevice(address)
            ?: throw IOException("Bluetooth is off")
        val preferences = appContext.getSharedPreferences(
            BluetoothSppObdLink.PREFS_NAME,
            Context.MODE_PRIVATE,
        )
        return BluetoothSppObdLink(device, preferences)
    }
}
