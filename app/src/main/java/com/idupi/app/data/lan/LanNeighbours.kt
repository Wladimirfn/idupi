package com.idupi.app.data.lan

/**
 * Best-effort IP → MAC from the kernel neighbour table (Hogar C3).
 *
 * Android 10+ usually blocks `/proc/net/arp` for apps, so [read] returns an
 * empty map there and discovery simply keeps the MACs its own protocols
 * revealed (mDNS `id=`, the LG/driver pairing payload). Parsing is pure so the
 * format is unit-tested independently of that restriction.
 */
object LanNeighbours {

    /** Parses `/proc/net/arp`; the header and incomplete entries are skipped. */
    fun parseArp(lines: Sequence<String>): Map<String, String> {
        val table = LinkedHashMap<String, String>()
        for (line in lines) {
            val parts = line.trim().split(WHITESPACE)
            if (parts.size < 4) continue
            val ip = parts[0]
            if (!IPV4.matches(ip)) continue
            // Flags column: 0x2 means the entry is complete.
            val flags = parts[2]
            if (flags.startsWith("0x") && flags.substring(2).toIntOrNull(16)?.and(0x2) == 0) {
                continue
            }
            val mac = LanRegistry.macOrNull(parts[3]) ?: continue
            table[ip] = mac
        }
        return table
    }

    /** The neighbour table, or an empty map when the platform hides it. */
    fun read(): Map<String, String> = runCatching {
        val file = java.io.File(PROC_ARP)
        if (!file.canRead()) return emptyMap()
        file.useLines { parseArp(it) }
    }.getOrDefault(emptyMap())

    private const val PROC_ARP = "/proc/net/arp"
    private val IPV4 = Regex("^\\d{1,3}(\\.\\d{1,3}){3}$")
    private val WHITESPACE = Regex("\\s+")
}
