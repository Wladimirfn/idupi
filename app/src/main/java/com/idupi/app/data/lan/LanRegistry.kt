package com.idupi.app.data.lan

import java.security.MessageDigest
import java.util.Locale

/**
 * Pure registry rules for the last-known LAN device list (lan-devices T1).
 *
 * A device is one row even when several protocols report it: merge matches by
 * IP, UUID or MAC (in that order of evidence), keeps the existing stable id,
 * and only overwrites fields the new discovery actually knows.
 */
object LanRegistry {

    /**
     * Canonical mDNS service type. A resolved `NsdServiceInfo` reports its
     * type with a leading dot (`._androidtvremote2._tcp`), so every
     * `startsWith("_...")` rule missed mDNS services: live 2026-11-28 the
     * Google TV stayed "other" with no driver and Spotify Connect was not a
     * speaker. Lowercase, no leading dots, no trailing `.local` / dot.
     */
    fun normalizeService(raw: String): String {
        var value = raw.trim().lowercase()
        value = value.trimStart('.')
        value = value.trimEnd('.')
        if (value.endsWith(".local")) value = value.removeSuffix(".local")
        return value.trimEnd('.')
    }


    const val MAX_DEVICES = 60

    /** Merges a fresh discovery into the stored list; unseen rows are kept. */
    fun merge(existing: List<LanDevice>, discovered: List<LanDevice>, nowMillis: Long): List<LanDevice> {
        val merged = existing.toMutableList()
        for (candidate in discovered) {
            if (candidate.ip.isBlank()) continue
            val index = merged.indexOfFirst { sameDevice(it, candidate) }
            if (index >= 0) {
                merged[index] = combine(merged[index], candidate, nowMillis)
            } else {
                merged += candidate.copy(
                    id = candidate.id.ifBlank { stableId(candidate.mac, candidate.uuid, candidate.ip) },
                    lastSeenMillis = maxOf(candidate.lastSeenMillis, nowMillis),
                )
            }
        }
        return merged
            .sortedByDescending { it.lastSeenMillis }
            .take(MAX_DEVICES)
    }

    /** One row per IP for the candidate list built by the discovery transports. */
    fun mergeByIp(candidates: List<LanDevice>, nowMillis: Long): List<LanDevice> {
        val byIp = LinkedHashMap<String, LanDevice>()
        for (candidate in candidates) {
            if (candidate.ip.isBlank()) continue
            val previous = byIp[candidate.ip]
            byIp[candidate.ip] = if (previous == null) {
                candidate.copy(lastSeenMillis = maxOf(candidate.lastSeenMillis, nowMillis))
            } else {
                combine(previous, candidate, nowMillis)
            }
        }
        return byIp.values.toList()
    }

    /**
     * Stable id for a device. Uses the first identity the network gave us:
     * normalized MAC, then mDNS UUID, then the IP. A device that later reveals
     * its MAC keeps the IP-based id from its first scan; matching is by IP/MAC,
     * so the id stays the same row.
     */
    fun stableId(mac: String?, uuid: String?, host: String?): String {
        val normalizedMac = macOrNull(mac) ?: mac?.trim()
        val key = listOf(normalizedMac, uuid, host)
            .firstOrNull { !it.isNullOrBlank() }
            ?.trim()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        if (key.isEmpty()) return "lan-unknown"
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray(Charsets.UTF_8))
        return "lan-" + digest.take(8).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** MAC-shaped mDNS ids are MACs; everything else is a protocol UUID. */
    fun macOrNull(value: String?): String? {
        val candidate = value?.trim()?.uppercase(Locale.ROOT) ?: return null
        val hex = candidate.replace(Regex("[^0-9A-F]"), "")
        return if (hex.length == 12) hex.chunked(2).joinToString(":") else null
    }

    private fun sameDevice(a: LanDevice, b: LanDevice): Boolean {
        if (a.ip.isNotBlank() && a.ip == b.ip) return true
        val aMac = macOrNull(a.mac)
        val bMac = macOrNull(b.mac)
        if (aMac != null && bMac != null && aMac == bMac) return true
        val aUuid = a.uuid?.takeIf { it.isNotBlank() }
        val bUuid = b.uuid?.takeIf { it.isNotBlank() }
        return aUuid != null && aUuid == bUuid
    }

    private fun combine(existing: LanDevice, incoming: LanDevice, nowMillis: Long): LanDevice =
        existing.copy(
            name = incoming.name.takeIf { it.isNotBlank() } ?: existing.name,
            ip = incoming.ip.takeIf { it.isNotBlank() } ?: existing.ip,
            kind = if (existing.kind != LanKind.OTHER) existing.kind else incoming.kind,
            manufacturer = incoming.manufacturer?.takeIf { it.isNotBlank() }
                ?: existing.manufacturer,
            model = incoming.model?.takeIf { it.isNotBlank() } ?: existing.model,
            vendor = incoming.vendor?.takeIf { it.isNotBlank() } ?: existing.vendor,
            driver = incoming.driver ?: existing.driver,
            capabilities = incoming.capabilities.ifEmpty { existing.capabilities },
            paired = existing.paired || incoming.paired,
            lastSeenMillis = maxOf(existing.lastSeenMillis, incoming.lastSeenMillis, nowMillis),
            mac = macOrNull(incoming.mac) ?: macOrNull(existing.mac),
            uuid = incoming.uuid?.takeIf { it.isNotBlank() } ?: existing.uuid,
            services = (existing.services + incoming.services).map(::normalizeService).distinct(),
            txt = existing.txt + incoming.txt,
            ports = (existing.ports + incoming.ports).distinct(),
        )
}
