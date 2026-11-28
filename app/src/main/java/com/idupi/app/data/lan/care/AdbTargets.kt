package com.idupi.app.data.lan.care

import com.idupi.app.data.lan.LanAddresses

/**
 * Pure adb target rules (home-control T6). The TV's Wireless debugging has a
 * pairing port and a different connect port; without a recorded port the
 * classic 5555 is the fallback.
 */
object AdbTargets {

    const val DEFAULT_PORT = 5555

    fun parsePort(value: Int?): Int? = value?.takeIf { it in 1..65535 }

    /** A private IPv4 or a plain hostname; anything else is refused. */
    fun parseHost(raw: String?): String? {
        val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (value.length > 200) return null
        if (value.any { it.isISOControl() || it.isWhitespace() }) return null
        if (LanAddresses.isPrivateIpv4(value)) return value
        if (IPV4.matches(value)) return null // a TV on this network is a private IPv4
        return value.takeIf { HOSTNAME.matches(it) }
    }

    fun target(deviceIp: String, host: String?, port: Int?): AdbTarget? {
        val resolvedHost = parseHost(host) ?: parseHost(deviceIp) ?: return null
        return AdbTarget(resolvedHost, parsePort(port) ?: DEFAULT_PORT)
    }

    private val IPV4 = Regex("""^(\d{1,3}\.){3}\d{1,3}$""")
    private val HOSTNAME = Regex(
        """^[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?(\.[A-Za-z0-9]([A-Za-z0-9-]*[A-Za-z0-9])?)*$"""
    )
}

/** Output cap for `adb-shell` and care commands: 8 KB with a visible cut. */
object CareOutput {

    const val MAX_CHARS = 8 * 1024

    fun cap(text: String, max: Int = MAX_CHARS): String {
        if (text.length <= max) return text
        return text.take(max) + "\n… (recortado a $max caracteres)"
    }
}
