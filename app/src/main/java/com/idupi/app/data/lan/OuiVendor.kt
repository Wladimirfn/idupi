package com.idupi.app.data.lan

import java.util.Locale

/**
 * Offline MAC-OUI vendor resolution (Hogar C3).
 *
 * The asset `assets/lan/oui_prefixes.tsv` is generated reproducibly by
 * `tools/gen_oui_prefixes.py` from the public IEEE registry: one `PREFIX\tVendor`
 * row per assignment, prefix = first three MAC octets as uppercase hex. This
 * object is pure so both the parser and [lookup] are unit-tested with a tiny
 * in-memory table; [fromAsset] just reads the real file once.
 *
 * A locally administered address (the 0x02 bit of the first octet, or an
 * all-zero OUI) belongs to a phone/PC with a randomized MAC, not to a vendor,
 * and is reported as such instead of "unknown".
 */
class OuiVendor(private val table: Map<String, String>) {

    /** Vendor for a MAC, or null when the OUI is not in the table. */
    fun vendorOf(mac: String?): String? = prefixOf(mac)?.let { table[it] }

    /**
     * What to show for a device: its vendor, or the private-MAC label, or null
     * (skip silently) when neither applies.
     */
    fun label(mac: String?): String? = when {
        mac.isNullOrBlank() -> null
        isLocallyAdministered(mac) -> PRIVATE_LABEL
        else -> vendorOf(mac)
    }

    /**
     * Fills the MAC from the neighbour table when discovery never saw one, then
     * resolves the brand and lets a recognizable brand refine the kind (LG +
     * AirPlay → TV). Devices whose MAC is still unknown are left untouched, so
     * nothing is invented.
     */
    fun enrich(devices: List<LanDevice>, arp: Map<String, String>): List<LanDevice> =
        devices.map { device ->
            val mac = LanRegistry.macOrNull(device.mac)
                ?: LanRegistry.macOrNull(arp[device.ip])
                ?: return@map device
            val vendor = label(mac)
            val kind = KindInference.infer(
                LanEvidence(
                    name = device.name,
                    services = device.services.toSet(),
                    txt = device.txt,
                    manufacturer = device.manufacturer,
                    model = device.model,
                    vendor = vendor,
                    ports = device.ports,
                )
            )
            device.copy(
                mac = mac,
                vendor = vendor,
                kind = when {
                    device.kind != LanKind.OTHER -> device.kind
                    else -> kind
                },
            )
        }

    companion object {

        const val PRIVATE_LABEL = "MAC privada (teléfono o PC)"

        /** First three octets as `AABBCC`, or null when the MAC is unreadable. */
        fun prefixOf(mac: String?): String? {
            val canonical = LanRegistry.macOrNull(mac) ?: return null
            return canonical.replace(":", "").take(PREFIX_CHARS)
        }

        /**
         * True when the address is locally administered: bit 0x02 of the first
         * octet set, or an all-zero OUI (Android's privacy placeholder).
         */
        fun isLocallyAdministered(mac: String?): Boolean {
            val canonical = LanRegistry.macOrNull(mac) ?: return false
            val firstOctet = canonical.substring(0, 2).toInt(16)
            if (firstOctet and 0x02 != 0) return true
            return canonical.replace(":", "").take(6) == "000000"
        }

        /** Parses the generated TSV; bad lines are skipped, never fatal. */
        fun parse(lines: Sequence<String>): OuiVendor {
            val table = HashMap<String, String>()
            for (line in lines) {
                val tab = line.indexOf('\t')
                if (tab <= 0) continue
                val prefix = line.substring(0, tab).trim().uppercase(Locale.ROOT)
                if (prefix.length != PREFIX_CHARS) continue
                if (prefix.any { it !in HEX }) continue
                val vendor = line.substring(tab + 1).trim()
                if (vendor.isEmpty()) continue
                if (prefix !in table) table[prefix] = vendor
            }
            return OuiVendor(table)
        }

        /** Reads and parses the bundled asset once. */
        fun fromAsset(context: android.content.Context): OuiVendor = runCatching {
            context.applicationContext.assets.open(ASSET).bufferedReader().useLines(::parse)
        }.getOrElse { OuiVendor(emptyMap()) }

        private const val ASSET = "lan/oui_prefixes.tsv"

        /** Hex characters of a MAC OUI: three octets. */
        private const val PREFIX_CHARS = 6

        private const val HEX = "0123456789ABCDEF"
    }
}
