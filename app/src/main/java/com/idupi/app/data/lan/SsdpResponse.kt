package com.idupi.app.data.lan

import java.util.Locale

/**
 * One SSDP `200 OK` response (lan-devices T1). Pure so the UDP transport can be
 * tested without sockets. Header names are case-insensitive per HTTP; the only
 * required field is a usable `LOCATION` URL.
 */
data class SsdpResponse(
    val location: String,
    val server: String? = null,
    val st: String? = null,
    val usn: String? = null,
) {
    companion object {

        fun parse(raw: String): SsdpResponse? {
            val lines = raw.replace("\r\n", "\n").split('\n')
            val status = lines.firstOrNull()?.trim().orEmpty()
            if (!status.startsWith("HTTP/") || !status.contains(" 200")) return null
            val headers = LinkedHashMap<String, String>()
            for (line in lines.drop(1)) {
                val separator = line.indexOf(':')
                if (separator <= 0) continue
                val key = line.substring(0, separator).trim().lowercase(Locale.ROOT)
                val value = line.substring(separator + 1).trim()
                if (key.isNotEmpty() && value.isNotEmpty()) headers[key] = value
            }
            val location = headers["location"]
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") }
                ?: return null
            return SsdpResponse(
                location = location,
                server = headers["server"],
                st = headers["st"],
                usn = headers["usn"],
            )
        }
    }
}
