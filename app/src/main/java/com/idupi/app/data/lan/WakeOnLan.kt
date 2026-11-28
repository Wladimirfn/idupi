package com.idupi.app.data.lan

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

/**
 * Wake-on-LAN shared by the TV drivers (lan-devices T2/T3): the magic packet
 * builder is pure and tested; [send] broadcasts it on the phone's Wi-Fi.
 */
object WakeOnLan {

    fun magicPacket(mac: String): ByteArray? {
        val normalized = LanRegistry.macOrNull(mac) ?: return null
        val bytes = normalized.split(':').map { it.toInt(16).toByte() }
        if (bytes.size != 6) return null
        val packet = ByteArray(6 + 16 * 6)
        for (index in 0 until 6) packet[index] = 0xFF.toByte()
        repeat(16) { round ->
            bytes.forEachIndexed { index, value ->
                packet[6 + round * 6 + index] = value
            }
        }
        return packet
    }

    /** Sends the packet to 255.255.255.255:9; false means the broadcast failed. */
    fun send(mac: String): Boolean {
        val packet = magicPacket(mac) ?: return false
        return runCatching {
            DatagramSocket().use { socket ->
                socket.broadcast = true
                socket.send(
                    DatagramPacket(
                        packet,
                        packet.size,
                        InetAddress.getByName("255.255.255.255"),
                        PORT,
                    )
                )
            }
            true
        }.getOrDefault(false)
    }

    private const val PORT = 9
}
