package com.idupi.app.data.lan

/**
 * LAN address sanity (lan-devices T1). The LG driver trusts the TV's
 * self-signed certificate, so it only ever opens that trusted socket to a
 * private IPv4 address; Wake-on-LAN is broadcast for the same reason.
 */
object LanAddresses {

    fun isPrivateIpv4(ip: String): Boolean {
        val parts = ip.split('.').map { it.toIntOrNull() ?: return false }
        if (parts.size != 4 || parts.any { it !in 0..255 }) return false
        return when {
            parts[0] == 10 -> true
            parts[0] == 192 && parts[1] == 168 -> true
            parts[0] == 172 && parts[1] in 16..31 -> true
            parts[0] == 169 && parts[1] == 254 -> true
            else -> false
        }
    }
}
