package com.idupi.app.data.lan

import java.text.Normalizer
import java.util.Locale

/**
 * Pure kind inference for a discovered LAN device (lan-devices T1).
 *
 * It only reads protocol evidence: mDNS service types and TXT keys, the UPnP
 * device type from the SSDP description, and manufacturer/model strings. No
 * Android API is touched, so every rule is unit-tested.
 */
object KindInference {

    fun infer(evidence: LanEvidence): LanKind {
        val services = evidence.services.map(LanRegistry::normalizeService)
        val text = normalize(
            listOfNotNull(evidence.manufacturer, evidence.model, evidence.name)
                .joinToString(" ")
        )
        val vendor = evidence.vendor?.let { normalize(it) }.orEmpty()
        val md = evidence.txt["md"]?.lowercase(Locale.ROOT).orEmpty()
        val upnp = evidence.upnpDeviceType?.lowercase(Locale.ROOT).orEmpty()

        // Protocol signals are stronger than names.
        if (services.any { it.startsWith("_androidtvremote2") } || md == "webos") {
            return LanKind.TV
        }
        // C3: a signed MAC vendor is stronger than a cryptic name. LG Innotek
        // ships TV network modules, so LG + an open AirPlay port (:7000) is a
        // TV even when the friendly name is an OEM string like "XP1GE".
        if (vendor == "lg" && (AIRPLAY_PORT in evidence.ports || hasWord(text, TV_WORDS))) {
            return LanKind.TV
        }
        if (upnp.contains("internetgatewaydevice") || upnp.contains("wandevice")) {
            return LanKind.ROUTER
        }
        if (services.any { it.startsWith("_amzn-wplay") }) return LanKind.PLAYER
        if (services.any { it.startsWith("_googlecast") }) return LanKind.PLAYER
        if (services.any { it.startsWith("_appletv") }) return LanKind.TV
        if (services.any { it.startsWith("_airplay") }) {
            return if (hasWord(text, AUDIO_WORDS)) LanKind.SPEAKER else LanKind.TV
        }
        if (services.any { it.startsWith("_spotify-connect") }) return LanKind.SPEAKER
        if (services.any { it.startsWith("_home-assistant") || it.startsWith("_hue") }) {
            return LanKind.HUB
        }
        if (services.any { it.startsWith("_wled") }) return LanKind.LIGHT
        if (services.any { it.startsWith("_shelly") || it.startsWith("_esphomelib") }) {
            return if (hasWord(text, LIGHT_WORDS)) LanKind.LIGHT else LanKind.SWITCH
        }
        if (services.any { it.startsWith("_matter") }) {
            return when {
                hasWord(text, HUB_WORDS) -> LanKind.HUB
                hasWord(text, LIGHT_WORDS) -> LanKind.LIGHT
                else -> LanKind.SWITCH
            }
        }
        if (services.any {
                it.startsWith("_workstation") || it.startsWith("_smb") || it.startsWith("_kdeconnect")
            }
        ) {
            return LanKind.COMPUTER
        }

        if (upnp.contains("mediarenderer")) {
            return when {
                hasWord(text, TV_WORDS) -> LanKind.TV
                hasWord(text, AUDIO_WORDS) -> LanKind.SPEAKER
                else -> LanKind.PLAYER
            }
        }
        if (upnp.contains("mediaserver")) return LanKind.COMPUTER

        return when {
            hasWord(text, ROUTER_WORDS) || text.contains("access point") ||
                text.contains("wi fi") -> LanKind.ROUTER
            hasWord(text, TV_WORDS) -> LanKind.TV
            hasWord(text, AUDIO_WORDS) -> LanKind.SPEAKER
            hasWord(text, HUB_WORDS) || text.contains("home assistant") -> LanKind.HUB
            hasWord(text, LIGHT_WORDS) -> LanKind.LIGHT
            hasWord(text, SWITCH_WORDS) -> LanKind.SWITCH
            else -> LanKind.OTHER
        }
    }

    private val TV_WORDS = setOf("tv", "television", "display", "screen", "bravia")
    private val AUDIO_WORDS = setOf(
        "speaker",
        "sound",
        "soundbar",
        "audio",
        "homepod",
        "sonos",
        "music",
    )
    private val LIGHT_WORDS = setOf(
        "wled",
        "light",
        "lights",
        "bulb",
        "lamp",
        "lampara",
        "luz",
        "luces",
        "dimmer",
        "rgbw",
        "led",
        "strip",
    )
    private val SWITCH_WORDS = setOf(
        "shelly",
        "switch",
        "plug",
        "relay",
        "enchufe",
        "interruptor",
        "socket",
        "outlet",
        "esphome",
    )
    private val HUB_WORDS = setOf(
        "homeassistant",
        "hass",
        "bridge",
        "hub",
        "zigbee",
    )
    private val ROUTER_WORDS = setOf("router", "gateway")

    /** AirPlay receiver port; an LG-branded host with it open is a TV. */
    private const val AIRPLAY_PORT = 7000

    /** Whole-token match: `tv` never matches `smartview`, `sonos` never `sonosx`. */
    private fun hasWord(text: String, words: Set<String>): Boolean {
        val tokens = text.split(' ').toSet()
        return words.any { tokens.contains(it) }
    }

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
}
