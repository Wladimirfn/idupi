package com.idupi.app.data.lan

import java.io.StringReader
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.xml.sax.InputSource

/**
 * The fields of a UPnP device description `LAN` needs (lan-devices T1):
 * friendly name, manufacturer, model, device type and UDN.
 *
 * Parsed with the JDK/Android DOM parser, never with regexes; DOCTYPE and
 * external entities are refused before parsing, so a hostile description
 * cannot expand into the process.
 */
data class UpnpDescription(
    val friendlyName: String? = null,
    val manufacturer: String? = null,
    val modelName: String? = null,
    val deviceType: String? = null,
    val udn: String? = null,
    /**
     * `serialNumber`; a few vendors put the MAC here (C3). Only ever used as a
     * MAC candidate, so a TV serial number is ignored by [LanRegistry.macOrNull].
     */
    val serialNumber: String? = null,
) {
    companion object {

        fun parse(xml: String): UpnpDescription? {
            if (xml.isBlank()) return null
            // Refuse DOCTYPE outright: a description never needs entities and
            // this works even if a platform parser ignores the secure feature.
            if (xml.contains("<!DOCTYPE", ignoreCase = true)) return null
            val document = runCatching {
                val factory = DocumentBuilderFactory.newInstance()
                runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching {
                    factory.setFeature(
                        "http://apache.org/xml/features/disallow-doctype-decl",
                        true,
                    )
                }
                runCatching { factory.setFeature(
                    "http://xml.org/sax/features/external-general-entities",
                    false,
                ) }
                runCatching { factory.setFeature(
                    "http://xml.org/sax/features/external-parameter-entities",
                    false,
                ) }
                factory.isExpandEntityReferences = false
                factory.newDocumentBuilder()
                    .parse(InputSource(StringReader(xml)))
            }.getOrNull() ?: return null

            val description = UpnpDescription(
                friendlyName = document.text("friendlyName"),
                manufacturer = document.text("manufacturer"),
                modelName = document.text("modelName"),
                deviceType = document.text("deviceType"),
                udn = document.text("UDN"),
                serialNumber = document.text("serialNumber"),
            )
            if (description == UpnpDescription()) return null
            return description
        }

        private fun org.w3c.dom.Document.text(tag: String): String? =
            getElementsByTagName(tag)
                .item(0)
                ?.textContent
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
    }
}
