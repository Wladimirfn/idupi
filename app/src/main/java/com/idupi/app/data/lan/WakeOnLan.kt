package com.idupi.app.data.lan

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Wake-on-LAN shared by the TV drivers (lan-devices T2/T3, C2).
 *
 * A magic packet alone on 255.255.255.255 is unreliable on Android: some
 * routers drop global broadcast and many TVs only wake on their subnet
 * broadcast or on a unicast to their last address. [plan] is pure and lists
 * every target/port the sender must hit; [send] broadcasts the packet to all
 * of them, repeated over ~1 s, so a TV that is off still receives it.
 */
object WakeOnLan {

    /** Ports a NIC may listen on for magic packets. */
    val PORTS = listOf(9, 7)

    /** Repeats per target, spread over [REPEAT_DELAY_MS] (~1 s total). */
    const val REPEATS = 3
    const val REPEAT_DELAY_MS = 350L

    fun magicPacket(mac: String): ByteArray? {
        val bytes = macBytes(mac) ?: return null
        val packet = ByteArray(6 + 16 * 6)
        for (index in 0 until 6) packet[index] = 0xFF.toByte()
        repeat(16) { round ->
            bytes.forEachIndexed { index, value ->
                packet[6 + round * 6 + index] = value
            }
        }
        return packet
    }

    /**
     * Every address the packet must reach for [ip]:
     *  1. the subnet broadcast (e.g. 192.168.1.255) — most routers forward it,
     *  2. the limited broadcast 255.255.255.255,
     *  3. the device's last-known unicast address.
     * Order matters: the subnet broadcast is the one routers usually allow.
     */
    fun targets(ip: String): List<String> {
        val broadcast = subnetBroadcast(ip)
        return listOfNotNull(
            broadcast,
            LIMITED_BROADCAST,
            ip.takeIf { LanAddresses.isPrivateIpv4(it) },
        ).distinct()
    }

    /** `192.168.1.9` -> `192.168.1.255` for a /24; null for a bad address. */
    fun subnetBroadcast(ip: String): String? {
        if (!LanAddresses.isPrivateIpv4(ip)) return null
        val parts = ip.split('.')
        if (parts.size != 4) return null
        return "${parts[0]}.${parts[1]}.${parts[2]}.255"
    }

    /** One (address, port) pair in the send plan; pure and testable. */
    data class Target(val address: String, val port: Int)

    /** The full send plan: every target × port, in order. */
    fun plan(ip: String): List<Target> =
        targets(ip).flatMap { address -> PORTS.map { Target(address, it) } }

    /** `AA:BB:CC:DD:EE:FF` -> 6 bytes; null when the MAC is unreadable. */
    fun macBytes(mac: String): ByteArray? {
        val normalized = LanRegistry.macOrNull(mac) ?: return null
        val bytes = normalized.split(':').map { it.toInt(16).toByte() }.toByteArray()
        return bytes.takeIf { it.size == 6 }
    }

    /**
     * Sends the magic packet to every planned target, [REPEATS] times, ~1 s
     * apart. Blocking: call it off the main thread. Returns false only when no
     * datagram could be sent at all.
     */
    fun send(mac: String, ip: String? = null): Boolean {
        val packet = magicPacket(mac) ?: return false
        return send(packet, ip)
    }

    /** Sends a prebuilt packet (see [send] for semantics). */
    fun send(packet: ByteArray, ip: String? = null): Boolean {
        val plan = if (ip.isNullOrBlank()) {
            listOf(Target(LIMITED_BROADCAST, PORTS.first()))
        } else {
            plan(ip)
        }
        return runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                var sent = false
                repeat(REPEATS) { round ->
                    for (target in plan) {
                        val address = runCatching { InetAddress.getByName(target.address) }
                            .getOrNull() ?: continue
                        val datagram = DatagramPacket(packet, packet.size, address, target.port)
                        if (runCatching { socket.send(datagram); true }.getOrDefault(false)) {
                            sent = true
                        }
                    }
                    if (round < REPEATS - 1 && REPEAT_DELAY_MS > 0) {
                        runCatching { Thread.sleep(REPEAT_DELAY_MS) }
                    }
                }
                sent
            }
        }.getOrDefault(false)
    }

    const val LIMITED_BROADCAST = "255.255.255.255"
}
