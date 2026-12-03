package com.idupi.app.data.vehicle

import com.idupi.app.data.vehicle.bridge.IduCarBridgeProtocol
import java.net.InetAddress
import java.net.URI
import java.net.URLEncoder

/** Quick bookmark shown on the IDUCar parked-mode web toolbar. */
data class CarWebBookmark(
    val id: String,
    val label: String,
    val url: String,
)

/**
 * Pure JVM security policy for the parked-only [IduCarParkedWebPanel] WebView.
 *
 * Strictly restricts navigation and network subresources to public HTTPS origins
 * and blocks loopback, RFC1918 LAN, link-local, Tailscale CGNAT/MagicDNS,
 * single-label hostnames, `.home.arpa`, and DNS records resolving to private IPs
 * so untrusted web pages can never probe `:8791` (IDUCar bridge), `:8788`
 * (`idupi-server`), or LAN smart-home devices.
 */
object IduCarWebPolicy {

    val BOOKMARKS: List<CarWebBookmark> = listOf(
        CarWebBookmark("youtube", "YouTube", "https://m.youtube.com"),
        CarWebBookmark("google", "Google", "https://www.google.com"),
        CarWebBookmark("maps", "Mapas", "https://maps.google.com"),
        CarWebBookmark("news", "Noticias", "https://news.google.com"),
    )

    val DEFAULT_URL: String = BOOKMARKS.first().url

    private val LOCAL_HOSTNAMES = setOf(
        "localhost",
        "localhost.localdomain",
        "ip6-localhost",
        "ip6-loopback",
        "0.0.0.0",
        "::1",
    )

    private val BLOCKED_SUFFIXES = listOf(
        ".local",
        ".localhost",
        ".internal",
        ".lan",
        ".home",
        ".home.arpa",
        ".ts.net",
    )

    /** Returns true only for public `https://` URLs with a non-local, non-private host. */
    fun isSafeNavigationUrl(rawUrl: String): Boolean {
        val uri = parseUri(rawUrl) ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = normalizedHost(uri) ?: return false
        return !isLocalOrPrivateHost(host)
    }

    /**
     * Returns true when a subresource/XHR URL uses cleartext `http://`, local
     * file/content/js schemes, or targets any private/local/single-label host.
     */
    fun isBlockedLocalTarget(rawUrl: String): Boolean {
        val uri = parseUri(rawUrl) ?: return true
        val scheme = uri.scheme?.lowercase().orEmpty()
        if (scheme == "http" || scheme == "file" || scheme == "content" || scheme == "javascript") {
            return true
        }
        if (scheme != "https") return false
        val host = normalizedHost(uri) ?: return true
        return isLocalOrPrivateHost(host)
    }

    /** Extracts the normalized lowercase host without brackets or trailing FQDN dots. */
    fun extractNormalizedHost(rawUrl: String): String? = parseUri(rawUrl)?.let(::normalizedHost)

    /** Returns true when a DNS-resolved IP address points to a private, loopback, or CGNAT network. */
    fun isPrivateResolvedAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val ip = addr.hostAddress?.substringBefore('%').orEmpty()
        return isPrivateIpLiteral(ip)
    }

    /** Pure string check for private, loopback, link-local, zero-net, CGNAT, or IPv6 ULA literals. */
    fun isPrivateIpLiteral(rawIp: String): Boolean {
        val ip = rawIp.trim().lowercase().removePrefix("[").removeSuffix("]").substringBefore('%')
        if (ip.isEmpty()) return true
        if (ip.contains(':')) {
            // Block loopback ::1, unspecified ::, IPv4-mapped ::ffff:*, ULA fc/fd, link-local fe80..febf.
            if (ip == "::" || ip == "::1" || ip.startsWith("::ffff:")) return true
            if (ip.startsWith("fc") || ip.startsWith("fd") ||
                ip.startsWith("fe8") || ip.startsWith("fe9") ||
                ip.startsWith("fea") || ip.startsWith("feb")
            ) {
                return true
            }
            return false
        }
        if (IduCarBridgeProtocol.isAllowedBridgeHost(ip, allowTailscaleCgnat = true)) return true
        val parts = ip.split('.')
        if (parts.size == 4 && parts.all { p -> p.isNotEmpty() && p.all { it in '0'..'9' } }) {
            val first = parts[0].toIntOrNull() ?: return true
            if (first == 0 || first == 127) return true
        }
        return false
    }

    /** Normalizes owner-typed input into a safe HTTPS URL or Google search URL. */
    fun normalizeUserInputToHttps(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.code < 32 }) return null
        if (trimmed.startsWith("https://", ignoreCase = true)) {
            return trimmed.takeIf { isSafeNavigationUrl(it) }
        }
        if (trimmed.startsWith("http://", ignoreCase = true)) {
            val upgraded = "https://" + trimmed.substring(7)
            return upgraded.takeIf { isSafeNavigationUrl(upgraded) }
        }
        val looksLikeDomain = !trimmed.contains(' ') &&
            trimmed.contains('.') &&
            !trimmed.contains("://") &&
            trimmed.none { it == ':' || it == '@' }
        if (looksLikeDomain) {
            val candidate = "https://$trimmed"
            if (isSafeNavigationUrl(candidate)) return candidate
        }
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        return "https://www.google.com/search?q=$encoded"
    }

    /** Compact hostname display for the automotive toolbar. */
    fun displayHost(rawUrl: String): String =
        extractNormalizedHost(rawUrl)?.removePrefix("www.")?.removePrefix("m.").orEmpty().ifBlank { "Web" }

    private fun parseUri(rawUrl: String): URI? = runCatching {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty() || trimmed.any { it.code < 32 }) return null
        URI(trimmed)
    }.getOrNull()

    private fun normalizedHost(uri: URI): String? =
        uri.host
            ?.trim()
            ?.lowercase()
            ?.removePrefix("[")
            ?.removeSuffix("]")
            ?.trimEnd('.')
            ?.takeIf { it.isNotEmpty() }

    private fun isLocalOrPrivateHost(host: String): Boolean {
        if (host.isEmpty()) return true
        if (host in LOCAL_HOSTNAMES) return true
        // Reject raw IPv6 literals and non-dotted single-label hostnames (e.g. Tailscale MagicDNS).
        if (host.contains(':') || !host.contains('.')) return true
        if (BLOCKED_SUFFIXES.any { host.endsWith(it) }) return true
        if (host.all { it in '0'..'9' } || host.startsWith("0x")) return true
        return isPrivateIpLiteral(host)
    }
}
