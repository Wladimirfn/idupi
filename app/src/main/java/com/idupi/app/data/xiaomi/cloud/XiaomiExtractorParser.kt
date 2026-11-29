package com.idupi.app.data.xiaomi.cloud

/**
 * Parses the console output of Xiaomi-cloud-tokens-extractor v1.5.1 (MIT).
 *
 * The output is a sequence of home headers followed by `---------` delimited
 * device blocks:
 *
 * ```
 * Devices found for server "us" @ home "123456":
 *    ---------
 *    NAME:      Smart Air Purifier 4
 *    ID:        1234567890
 *    MAC:       AA:BB:CC:DD:EE:01
 *    IP:        192.168.1.50
 *    TOKEN:     0011223344556677
 *    MODEL:     zhimi.airp.mb5
 *    ---------
 * ```
 *
 * Only known field names are read; unknown lines are ignored.
 */
object XiaomiExtractorParser {

    private val HOME_HEADER = Regex("""Devices found for server "([^"]+)" @ home "([^"]+)":""")
    private val FIELD_NAMES = setOf("NAME", "ID", "MAC", "IP", "TOKEN", "MODEL", "BLE KEY")

    fun parse(text: String): List<XiaomiDeviceCandidate> {
        val devices = mutableListOf<XiaomiDeviceCandidate>()
        var server: String? = null
        var home: String? = null
        var fields = mutableMapOf<String, String>()

        fun flush() {
            if (fields.isEmpty()) return
            val did = fields["ID"]
            if (!did.isNullOrBlank()) {
                devices += XiaomiDeviceCandidate(
                    did = did,
                    name = fields["NAME"].orEmpty(),
                    model = fields["MODEL"].orEmpty(),
                    mac = fields["MAC"].orEmpty(),
                    ip = fields["IP"].orEmpty(),
                    token = fields["TOKEN"].orEmpty(),
                    beaconKey = fields["BLE KEY"]?.takeIf { it.isNotBlank() },
                    home = home.orEmpty(),
                    server = server,
                )
            }
            fields = mutableMapOf()
        }

        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue

            val header = HOME_HEADER.matchEntire(line)
            if (header != null) {
                flush()
                server = header.groupValues[1]
                home = header.groupValues[2]
                continue
            }

            if (line.length >= 3 && line.all { it == '-' }) {
                flush()
                continue
            }

            val colon = line.indexOf(':')
            if (colon <= 0 || colon > MAX_FIELD_NAME_LENGTH) continue
            val name = line.substring(0, colon).trim().uppercase()
            if (name !in FIELD_NAMES) continue
            fields[name] = line.substring(colon + 1).trim()
        }
        flush()

        return devices.distinctBy { it.did }
    }

    private const val MAX_FIELD_NAME_LENGTH = 20
}
