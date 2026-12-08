package com.idupi.app.data.lan

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Reliable "Encender" for a TV that is off (Hogar C2).
 *
 * Sends the magic packet (see [WakeOnLan]) holding a Wi-Fi MulticastLock so the
 * NIC forwards the broadcast, then polls the driver's control port for up to
 * [POLL_TIMEOUT_MS] and reports "Encendiendo…" → "Encendido" or the on-TV
 * setting hint when it never comes back.
 */
class LanPowerOn(context: Context) {

    private val appContext = context.applicationContext

    /**
     * Sends the packet for [mac] to every target built from [ip] and waits for
     * the device to answer on [ports]. A null/blank MAC means we never learned
     * it: report [PowerOnPlan.NEEDS_MAC] so the owner turns it on once.
     */
    suspend fun powerOn(
        name: String,
        mac: String?,
        ip: String,
        ports: List<Int>,
        hint: String,
    ): LanDriverResult = withContext(Dispatchers.IO) {
        val clean = LanRegistry.macOrNull(mac)
            ?: return@withContext LanDriverResult(false, PowerOnPlan.NEEDS_MAC)
        val packet = WakeOnLan.magicPacket(clean)
            ?: return@withContext LanDriverResult(false, PowerOnPlan.NEEDS_MAC)
        val lock = multicastLock()
        val sent = try {
            WakeOnLan.send(packet, ip)
        } finally {
            runCatching { lock?.release() }
        }
        if (!sent) {
            return@withContext LanDriverResult(
                false,
                "No pude enviar el encendido. Revisa que el teléfono esté en la misma Wi-Fi.",
            )
        }
        Log.i(TAG, "wol sent pkg=${name.length} targets=${WakeOnLan.targets(ip).size}")
        if (ports.isEmpty() || awaitReachable(ip, ports)) {
            return@withContext LanDriverResult(true, "Encendido «$name».")
        }
        // Sent fine but never answered: the TV setting is the usual cause.
        LanDriverResult(false, hint)
    }

    /** Polls the ports until one accepts a connection or the timeout passes. */
    private suspend fun awaitReachable(ip: String, ports: List<Int>): Boolean {
        val deadline = System.currentTimeMillis() + POLL_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            for (port in ports) {
                if (reachable(ip, port, PROBE_TIMEOUT_MS)) return true
            }
            delay(POLL_INTERVAL_MS)
        }
        return false
    }

    private fun reachable(ip: String, port: Int, timeoutMs: Int): Boolean = runCatching {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    }.getOrDefault(false)

    private fun multicastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifi?.createMulticastLock("idupi-wol")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

    private companion object {
        const val TAG = "IdupiLan"
        const val POLL_TIMEOUT_MS = 20_000L
        const val POLL_INTERVAL_MS = 1_500L
        const val PROBE_TIMEOUT_MS = 600
    }
}
