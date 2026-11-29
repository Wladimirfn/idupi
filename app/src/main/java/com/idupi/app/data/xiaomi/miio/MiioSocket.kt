package com.idupi.app.data.xiaomi.miio

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/** One datagram received during discovery, with its sender. */
data class MiioDatagram(val address: InetAddress, val bytes: ByteArray)

/**
 * UDP surface of the miIO client. Production uses [DatagramMiioSocket]; tests
 * replace it with a scripted fake so retries, timeouts and discovery never
 * open a real port.
 */
interface MiioSocket {

    /** Sends [data] to `address:port` and returns the reply, or null on timeout. */
    suspend fun exchange(
        address: InetAddress,
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
    ): ByteArray?

    /**
     * Sends the same datagram to every [targets] address and collects the
     * replies that arrive inside [timeoutMs].
     */
    suspend fun broadcast(
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
        targets: List<InetAddress>,
    ): List<MiioDatagram>
}

/** Real UDP socket: connected exchanges and subnet broadcast discovery. */
class DatagramMiioSocket : MiioSocket {

    override suspend fun exchange(
        address: InetAddress,
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
    ): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(address, port)
                socket.send(DatagramPacket(data, data.size))
                val buffer = ByteArray(MAX_DATAGRAM)
                val reply = DatagramPacket(buffer, buffer.size)
                socket.receive(reply)
                reply.data.copyOfRange(reply.offset, reply.offset + reply.length)
            }
        }.getOrNull()
    }

    override suspend fun broadcast(
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
        targets: List<InetAddress>,
    ): List<MiioDatagram> = withContext(Dispatchers.IO) {
        if (targets.isEmpty()) return@withContext emptyList()
        val replies = mutableListOf<MiioDatagram>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                for (target in targets) {
                    runCatching { socket.send(DatagramPacket(data, data.size, target, port)) }
                }
                val deadline = System.currentTimeMillis() + timeoutMs
                val buffer = ByteArray(MAX_DATAGRAM)
                while (true) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    socket.soTimeout = remaining.toInt()
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        socket.receive(packet)
                    } catch (timeout: SocketTimeoutException) {
                        break
                    }
                    replies += MiioDatagram(
                        address = packet.address,
                        bytes = packet.data.copyOfRange(packet.offset, packet.offset + packet.length),
                    )
                }
            }
        }
        replies
    }

    private companion object {
        const val MAX_DATAGRAM = 1024
    }
}

/**
 * Finds a device whose cloud IP moved: broadcasts the hello datagram on the
 * local /24 broadcasts (plus the global broadcast) and matches the reply did.
 */
class MiioDiscovery(
    private val socket: MiioSocket,
    private val targets: () -> List<InetAddress> = { LocalSubnets.broadcasts() },
) {

    suspend fun findByDid(did: Long, port: Int = MiioCodec.PORT): MiioDatagram? {
        val hello = MiioCodec.hello()
        repeat(ATTEMPTS) {
            val replies = socket.broadcast(port, hello, TIMEOUT_MS, targets())
            for (reply in replies) {
                val info = MiioCodec.parseHello(reply.bytes) ?: continue
                if (info.did == did) return reply
            }
        }
        return null
    }

    private companion object {
        const val ATTEMPTS = 2
        const val TIMEOUT_MS = 1200
    }
}

/** Local broadcast addresses for miIO discovery, computed per /24. */
object LocalSubnets {

    fun broadcasts(): List<InetAddress> {
        val addresses = linkedSetOf<InetAddress>()
        runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                addresses += InetAddress.getByName("255.255.255.255")
            }
        }
        runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback }
                .flatMap { it.interfaceAddresses }
                .mapNotNull { it.broadcast }
                .forEach { addresses += it }
        }
        return addresses.toList()
    }
}
