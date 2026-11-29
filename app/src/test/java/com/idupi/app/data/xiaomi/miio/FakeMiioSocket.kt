package com.idupi.app.data.xiaomi.miio

import java.net.InetAddress

/**
 * Scripted UDP socket for the miIO tests: every exchange is recorded and the
 * reply comes from a lambda, so retries, timeouts and rediscovery are driven
 * deterministically without opening a port.
 */
internal class FakeMiioSocket : MiioSocket {

    /** address to bytes sent; both hello and requests land here. */
    val exchanges = mutableListOf<Pair<InetAddress, ByteArray>>()
    val broadcasts = mutableListOf<List<InetAddress>>()
    var broadcastReplies: List<MiioDatagram> = emptyList()

    var handler: (InetAddress, ByteArray) -> ByteArray? = { _, _ -> null }

    override suspend fun exchange(
        address: InetAddress,
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
    ): ByteArray? {
        exchanges += address to data
        return handler(address, data)
    }

    override suspend fun broadcast(
        port: Int,
        data: ByteArray,
        timeoutMs: Int,
        targets: List<InetAddress>,
    ): List<MiioDatagram> {
        broadcasts += targets
        return broadcastReplies
    }
}
