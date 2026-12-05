package com.idupi.app.data.lan.roku

import com.idupi.app.data.lan.LanAction
import java.io.StringReader
import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/** One Roku app from `/query/apps`. */
data class RokuApp(val id: String, val name: String)

/** Current volume from `/query/volume`. */
data class RokuVolume(val level: Int, val max: Int, val muted: Boolean)

/** Model and software from `/query/device-info`. */
data class RokuDeviceInfo(
    val model: String? = null,
    val softwareVersion: String? = null,
    val serial: String? = null,
    val friendlyName: String? = null,
)

/**
 * Roku ECP request builders and parsers (lan-devices T3). The protocol is
 * plain HTTP on port 8060, no pairing: `/keypress/<Key>` and `/launch/<id>`,
 * with the app catalogue read from `/query/apps`.
 */
object RokuProtocol {

    const val DRIVER_ID = "roku"
    const val PORT = 8060

    fun keyPressPath(action: LanAction): String? = when (action) {
        LanAction.PowerOff -> "PowerOff"
        LanAction.PowerOn -> "PowerOn"
        is LanAction.VolumeUp -> "VolumeUp"
        is LanAction.VolumeDown -> "VolumeDown"
        LanAction.MuteOn, LanAction.MuteOff -> "VolumeMute"
        LanAction.Home -> "Home"
        LanAction.Back -> "Back"
        LanAction.Up -> "Up"
        LanAction.Down -> "Down"
        LanAction.Left -> "Left"
        LanAction.Right -> "Right"
        LanAction.Ok -> "Select"
        LanAction.Play, LanAction.Pause -> "Play"
        // ECP's search key (C4) opens the Roku search screen.
        LanAction.TvSearch -> "Search"
        else -> null
    }

    fun keyPressUrl(ip: String, key: String): String = "http://$ip:$PORT/keypress/$key"

    fun launchUrl(ip: String, appId: String): String =
        "http://$ip:$PORT/launch/" + URLEncoder.encode(appId, Charsets.UTF_8.name())
            .replace("+", "%20")

    fun appsUrl(ip: String): String = "http://$ip:$PORT/query/apps"

    fun volumeUrl(ip: String): String = "http://$ip:$PORT/query/volume"

    /** Parses `<volume><max>100</max><level>25</level><muted>false</muted></volume>`. */
    fun parseVolume(xml: String): RokuVolume? {
        if (xml.isBlank()) return null
        val document = runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        }.getOrNull() ?: return null
        fun text(tag: String): String? =
            document.getElementsByTagName(tag).item(0)?.textContent?.trim()
                ?.takeIf { it.isNotEmpty() }
        val level = text("level")?.toIntOrNull() ?: return null
        val max = text("max")?.toIntOrNull()?.takeIf { it > 0 } ?: 100
        val muted = text("muted")?.lowercase() == "true"
        return RokuVolume(level.coerceIn(0, max), max, muted)
    }

    /** Parses the fields of `/query/device-info`. */
    fun parseDeviceInfo(xml: String): RokuDeviceInfo? {
        if (xml.isBlank()) return null
        val document = runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        }.getOrNull() ?: return null
        fun text(tag: String): String? =
            document.getElementsByTagName(tag).item(0)?.textContent?.trim()
                ?.takeIf { it.isNotEmpty() }
        val info = RokuDeviceInfo(
            model = text("modelName"),
            softwareVersion = text("softwareVersion"),
            serial = text("serialNumber"),
            friendlyName = text("friendly-device-name") ?: text("user-device-name"),
        )
        if (info == RokuDeviceInfo()) return null
        return info
    }

    /** Parses `<apps><app id="12">Netflix</app>…</apps>`. */
    fun parseApps(xml: String): List<RokuApp> {
        if (xml.isBlank()) return emptyList()
        val document = runCatching {
            val factory = DocumentBuilderFactory.newInstance()
            runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
            runCatching {
                factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
            factory.isExpandEntityReferences = false
            factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        }.getOrNull() ?: return emptyList()
        val nodes = document.getElementsByTagName("app")
        return buildList {
            for (index in 0 until nodes.length) {
                val node = nodes.item(index)
                val id = node.attributes?.getNamedItem("id")?.nodeValue?.trim()
                    ?.takeIf { it.isNotEmpty() } ?: continue
                val name = node.textContent?.trim().orEmpty().ifEmpty { id }
                add(RokuApp(id, name))
            }
        }
    }

    /** App id for a name, an exact id, or a fuzzy title match. */
    fun appIdFor(query: String, apps: List<RokuApp>): String? {
        val raw = query.trim()
        if (raw.isEmpty()) return null
        if (raw.all { it.isDigit() }) return raw
        val wanted = key(raw)
        val exact = apps.firstOrNull { key(it.name) == wanted || key(it.id) == wanted }
        val prefix = apps.firstOrNull { key(it.name).startsWith(wanted) }
        val contains = apps.firstOrNull { key(it.name).contains(wanted) }
        return (exact ?: prefix ?: contains)?.id
    }

    fun supportedNames(apps: List<RokuApp>): List<String> =
        apps.map { it.name }.filter { it.isNotBlank() }.take(8)

    private fun key(raw: String): String =
        Normalizer.normalize(raw.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val COMBINING_MARKS = Regex("\\p{Mn}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
}
