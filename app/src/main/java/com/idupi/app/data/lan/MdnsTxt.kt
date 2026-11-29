package com.idupi.app.data.lan

import java.util.Locale

/**
 * Decoded mDNS TXT records (lan-devices T1).
 *
 * NsdManager hands the TXT entries as raw bytes; Chromecast/webOS/HomeKit put
 * their identity there (`md=WEBOS`, `fn=Friendly name`, `id=<mac>`). Keys are
 * lowercased, values trimmed and invalid UTF-8 bytes dropped instead of failing
 * the whole service.
 */
object MdnsTxt {

    fun parse(attributes: Map<String, ByteArray>): Map<String, String> {
        val decoded = LinkedHashMap<String, String>()
        for ((rawKey, rawValue) in attributes) {
            val key = rawKey.trim().lowercase(Locale.ROOT)
            if (key.isEmpty()) continue
            val value = runCatching { String(rawValue, Charsets.UTF_8) }.getOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            decoded[key] = value
        }
        return decoded
    }

    /** Friendly name from TXT, else the advertised instance name. */
    fun displayName(serviceName: String, txt: Map<String, String>): String {
        val friendly = txt["fn"]?.trim()?.takeIf { it.isNotEmpty() }
        if (friendly != null) return friendly
        // Android advertises "LG webOS TV E533._hap._tcp.local."; the useful
        // part is before the first dot-suffixed service type.
        return serviceName.substringBefore("._").trim().ifEmpty { serviceName }
    }
}
