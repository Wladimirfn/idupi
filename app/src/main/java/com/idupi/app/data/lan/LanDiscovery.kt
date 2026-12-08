package com.idupi.app.data.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Finds the devices on the phone's Wi-Fi (lan-devices T1).
 *
 * Two transports feed one list: mDNS through NsdManager for the Design service
 * types, and SSDP M-SEARCH over UDP followed by each LOCATION's UPnP
 * description. Results merge by IP; the driver and kind are inferred from the
 * merged protocol evidence. Every failure is contained: a missing permission,
 * an OEM NsdManager quirk or a dead LOCATION only removes part of the evidence,
 * never the whole scan.
 */
class LanDiscovery(
    context: Context,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    private val ouis: OuiVendor = OuiVendor.fromAsset(context),
) {

    private val appContext = context.applicationContext
    private val http = OkHttpClient.Builder()
        .connectTimeout(DESCRIPTION_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        .readTimeout(DESCRIPTION_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        .callTimeout(DESCRIPTION_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
        .build()

    suspend fun discover(): List<LanDevice> = withContext(Dispatchers.IO) {
        coroutineScope {
            val mdns = async {
                if (!LanPermissions.hasNearby(appContext)) {
                    emptyList()
                } else {
                    runCatching { discoverMdns() }.getOrElse {
                        Log.w(TAG, "mdns failed: ${it.javaClass.simpleName}")
                        emptyList()
                    }
                }
            }
            val ssdp = async {
                runCatching { discoverSsdp() }.getOrElse {
                    Log.w(TAG, "ssdp failed: ${it.javaClass.simpleName}")
                    emptyList()
                }
            }
            val mdnsDevices = mdns.await()
            val ssdpDevices = ssdp.await()
            val merged = LanRegistry.mergeByIp(mdnsDevices + ssdpDevices, nowMillis())
                .map(::withTizenPort)
            Log.i(
                TAG,
                "scan mdns=${mdnsDevices.size} ssdp=${ssdpDevices.size} merged=${merged.size}",
            )
            merged
        }
    }

    /**
     * Samsung Tizen listens on 8002. The SSDP description already says
     * Samsung + TV for most units; this bounded probe covers a TV-ish device
     * whose description is missing and only the port identifies it.
     */
    private fun withTizenPort(device: LanDevice): LanDevice {
        if (TIZEN_PORT in device.ports) return device
        val likelyTv = device.kind == LanKind.TV ||
            device.manufacturer?.contains("samsung", ignoreCase = true) == true ||
            device.name.contains("samsung", ignoreCase = true) ||
            device.model?.contains("samsung", ignoreCase = true) == true
        if (!likelyTv) return device
        val open = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(device.ip, TIZEN_PORT), TIZEN_PROBE_MS)
                true
            }
        }.getOrDefault(false)
        return if (open) device.copy(ports = device.ports + TIZEN_PORT) else device
    }

    // --- mDNS -------------------------------------------------------------

    private suspend fun discoverMdns(): List<LanDevice> = coroutineScope {
        val nsd = appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@coroutineScope emptyList()
        val resolved = Channel<LanDevice>(Channel.UNLIMITED)
        val pending = Channel<NsdServiceInfo>(Channel.UNLIMITED)
        val seen = HashSet<String>()

        // NsdManager resolves one service at a time. A single worker drains the
        // queue while the discovery listeners only enqueue.
        val resolver = launch(Dispatchers.IO) {
            for (info in pending) {
                val result = resolve(nsd, info) ?: continue
                val candidate = candidateFrom(result) ?: continue
                resolved.send(candidate)
            }
            resolved.close()
        }

        // Batch discovery types so OEM NsdManager stacks never hit FAILURE_MAX_LIMIT
        // when scanning media + smart-home + local-peer protocols.
        for (batch in SERVICE_TYPES.chunked(MAX_CONCURRENT_MDNS)) {
            val listeners = batch.map { type ->
                launch(Dispatchers.IO) {
                    val listener = object : NsdManager.DiscoveryListener {
                        override fun onDiscoveryStarted(serviceType: String) = Unit

                        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                            val key = "${serviceInfo.serviceName}|${serviceInfo.serviceType}"
                            synchronized(seen) {
                                if (seen.add(key)) pending.trySend(serviceInfo)
                            }
                        }

                        override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                        override fun onDiscoveryStopped(serviceType: String) = Unit
                        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                            Log.w(TAG, "mdns start failed type=$serviceType code=$errorCode")
                        }

                        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
                    }
                    try {
                        nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                    } catch (error: Exception) {
                        Log.w(TAG, "mdns unavailable type=$type: ${error.javaClass.simpleName}")
                        return@launch
                    }
                    try {
                        delay(MDNS_WINDOW_MS)
                    } finally {
                        runCatching { nsd.stopServiceDiscovery(listener) }
                    }
                }
            }
            listeners.forEach { it.join() }
        }
        // Let the last resolutions land, then stop the queue.
        delay(RESOLVE_GRACE_MS)
        pending.close()
        resolver.join()

        buildList {
            for (candidate in resolved) add(candidate)
        }
    }

    private suspend fun resolve(nsd: NsdManager, info: NsdServiceInfo): NsdServiceInfo? {
        val deferred = CompletableDeferred<NsdServiceInfo?>()
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                deferred.complete(null)
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                deferred.complete(serviceInfo)
            }
        }
        try {
            nsd.resolveService(info, listener)
        } catch (error: Exception) {
            return null
        }
        return withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { deferred.await() }
    }

    private fun candidateFrom(info: NsdServiceInfo): LanDevice? {
        val ip = addressOf(info) ?: return null
        val txt = runCatching { MdnsTxt.parse(info.attributes) }.getOrDefault(emptyMap())
        val serviceType = LanRegistry.normalizeService(info.serviceType.orEmpty())
        val name = MdnsTxt.displayName(info.serviceName.orEmpty(), txt)
        val idValue = txt["id"]
        val mac = LanRegistry.macOrNull(idValue)
        val uuid = idValue?.takeIf { mac == null }
        val ports = listOfNotNull(info.port.takeIf { it > 0 })
        val vendor = ouis.label(mac)
        val kind = KindInference.infer(
            LanEvidence(
                name = name,
                services = setOf(serviceType),
                txt = txt,
                model = txt["md"] ?: txt["model"],
                vendor = vendor,
                ports = ports,
            )
        )
        return LanDevice(
            id = LanRegistry.stableId(mac, uuid, ip),
            name = name,
            ip = ip,
            kind = kind,
            manufacturer = txt["manufacturer"],
            model = txt["md"] ?: txt["model"],
            vendor = vendor,
            lastSeenMillis = nowMillis(),
            mac = mac,
            uuid = uuid,
            services = listOf(serviceType),
            txt = txt,
            ports = ports,
        )
    }

    private fun addressOf(info: NsdServiceInfo): String? = runCatching {
        @Suppress("DEPRECATION")
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            info.hostAddresses
        } else {
            listOfNotNull(info.host)
        }
        addresses.firstOrNull { it is Inet4Address }?.hostAddress
            ?: addresses.firstOrNull()?.hostAddress
    }.getOrNull()

    // --- SSDP -------------------------------------------------------------

    private suspend fun discoverSsdp(): List<LanDevice> {
        val responses = LinkedHashMap<String, SsdpResponse>()
        val lock = multicastLock()
        try {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.soTimeout = RECEIVE_POLL_MS
                val address = InetAddress.getByName(SSDP_HOST)
                repeat(SSDP_ROUNDS) {
                    val payload = M_SEARCH.toByteArray(Charsets.UTF_8)
                    socket.send(DatagramPacket(payload, payload.size, address, SSDP_PORT))
                    val deadline = SystemClock.elapsedRealtime() + SSDP_WINDOW_MS
                    while (SystemClock.elapsedRealtime() < deadline) {
                        val buffer = ByteArray(MAX_DATAGRAM)
                        val packet = DatagramPacket(buffer, buffer.size)
                        try {
                            socket.receive(packet)
                        } catch (_: SocketTimeoutException) {
                            continue
                        }
                        val raw = String(packet.data, 0, packet.length, Charsets.UTF_8)
                        val response = SsdpResponse.parse(raw) ?: continue
                        responses.putIfAbsent(response.location, response)
                    }
                }
            }
        } finally {
            runCatching { lock?.release() }
        }

        return responses.values
            .take(MAX_DESCRIPTIONS)
            .mapNotNull { describe(it) }
    }

    private suspend fun describe(response: SsdpResponse): LanDevice? = runCatching {
        val location = runCatching { URI(response.location) }.getOrNull() ?: return null
        val host = location.host ?: return null
        val xml = runInterruptible(Dispatchers.IO) {
            http.newCall(
                Request.Builder()
                    .url(response.location)
                    .header("User-Agent", "IDUPI/1.0 UPnP/1.1")
                    .build()
            ).execute().use { call ->
                if (!call.isSuccessful) return@use null
                call.peekBody(MAX_DESCRIPTION_BYTES).string()
            }
        } ?: return null
        val description = UpnpDescription.parse(xml)
        val name = description?.friendlyName
            ?: response.server?.substringBefore('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: host
        val deviceType = description?.deviceType ?: response.st
        val udn = description?.udn?.removePrefix("uuid:")?.takeIf { it.isNotBlank() }
        val ports = listOfNotNull(location.port.takeIf { it > 0 })
        val vendor = ouis.label(description?.serialNumber?.let(LanRegistry::macOrNull))
        val evidence = LanEvidence(
            name = name,
            services = setOfNotNull(response.st),
            upnpDeviceType = deviceType,
            manufacturer = description?.manufacturer,
            model = description?.modelName,
            vendor = vendor,
            ports = ports,
        )
        LanDevice(
            id = LanRegistry.stableId(null, udn, host),
            name = name,
            ip = host,
            kind = KindInference.infer(evidence),
            manufacturer = description?.manufacturer,
            model = description?.modelName,
            vendor = vendor,
            lastSeenMillis = nowMillis(),
            uuid = udn,
            mac = description?.serialNumber?.let(LanRegistry::macOrNull),
            services = listOfNotNull(response.st),
            ports = ports,
        )
    }.getOrElse {
        if (it is CancellationException) throw it
        Log.w(TAG, "description failed: ${it.javaClass.simpleName}")
        null
    }

    private fun multicastLock(): WifiManager.MulticastLock? = runCatching {
        val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        wifi?.createMulticastLock("idupi-lan")?.apply {
            setReferenceCounted(false)
            acquire()
        }
    }.getOrNull()

    private companion object {
        const val TAG = "IdupiLan"
        const val MDNS_WINDOW_MS = 3_000L
        const val MAX_CONCURRENT_MDNS = 7
        const val RESOLVE_TIMEOUT_MS = 2_000L
        const val RESOLVE_GRACE_MS = 600L
        const val SSDP_HOST = "239.255.255.250"
        const val SSDP_PORT = 1900
        const val SSDP_ROUNDS = 2
        const val SSDP_WINDOW_MS = 3_000L
        const val RECEIVE_POLL_MS = 400
        const val MAX_DATAGRAM = 4096
        const val MAX_DESCRIPTIONS = 16
        const val MAX_DESCRIPTION_BYTES = 256L * 1024L
        const val DESCRIPTION_TIMEOUT_MS = 2_000L
        const val TIZEN_PORT = 8002
        const val TIZEN_PROBE_MS = 400

        val SERVICE_TYPES = listOf(
            // Media & TVs
            "_androidtvremote2._tcp",
            "_googlecast._tcp",
            "_hap._tcp",
            "_airplay._tcp",
            "_spotify-connect._tcp",
            "_amzn-wplay._tcp",
            // Open local-first smart home & peer protocols
            "_home-assistant._tcp",
            "_shelly._tcp",
            "_wled._tcp",
            "_hue._tcp",
            "_esphomelib._tcp",
            "_matter._tcp",
            "_kdeconnect._tcp",
        )

        const val M_SEARCH = "M-SEARCH * HTTP/1.1\r\n" +
            "HOST: 239.255.255.250:1900\r\n" +
            "MAN: \"ssdp:discover\"\r\n" +
            "MX: 2\r\n" +
            "ST: ssdp:all\r\n" +
            "\r\n"
    }
}
