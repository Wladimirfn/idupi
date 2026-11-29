package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SSDP response and UPnP description parsing used by the scan. */
class SsdpUpnpTest {

    @Test
    fun `parses a 200 ok and its headers case-insensitively`() {
        val response = SsdpResponse.parse(
            "HTTP/1.1 200 OK\r\n" +
                "CACHE-CONTROL: max-age=1800\r\n" +
                "LOCATION: http://192.168.1.1:5000/rootDesc.xml\r\n" +
                "SERVER: Linux/4.9 UPnP/1.1 MiniUPnPd/2.1\r\n" +
                "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n" +
                "USN: uuid:abcd::urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n" +
                "\r\n"
        )
        assertEquals(
            "http://192.168.1.1:5000/rootDesc.xml",
            response?.location,
        )
        assertEquals(
            "urn:schemas-upnp-org:device:InternetGatewayDevice:1",
            response?.st,
        )
        assertEquals("uuid:abcd::urn:schemas-upnp-org:device:InternetGatewayDevice:1", response?.usn)
        assertEquals("Linux/4.9 UPnP/1.1 MiniUPnPd/2.1", response?.server)
    }

    @Test
    fun `refuses non-200 and missing location`() {
        assertNull(SsdpResponse.parse("HTTP/1.1 404 Not Found\r\nLOCATION: http://x/\r\n"))
        assertNull(SsdpResponse.parse("HTTP/1.1 200 OK\r\nST: upnp:rootdevice\r\n"))
        assertNull(SsdpResponse.parse("not a response"))
        assertNull(SsdpResponse.parse("HTTP/1.1 200 OK\r\nLOCATION: file:///etc/passwd\r\n"))
    }

    @Test
    fun `parses the fields of a upnp device description`() {
        val description = UpnpDescription.parse(
            """
            <?xml version="1.0"?>
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <specVersion><major>1</major><minor>0</minor></specVersion>
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>LG webOS TV E533</friendlyName>
                <manufacturer>LG Electronics</manufacturer>
                <modelName>OLED55</modelName>
                <UDN>uuid:1234-5678</UDN>
              </device>
            </root>
            """.trimIndent()
        )
        assertEquals("LG webOS TV E533", description?.friendlyName)
        assertEquals("LG Electronics", description?.manufacturer)
        assertEquals("OLED55", description?.modelName)
        assertEquals("urn:schemas-upnp-org:device:MediaRenderer:1", description?.deviceType)
        assertEquals("uuid:1234-5678", description?.udn)
    }

    @Test
    fun `malformed and doctype descriptions are refused`() {
        assertNull(UpnpDescription.parse(""))
        assertNull(UpnpDescription.parse("<root>"))
        assertNull(UpnpDescription.parse("<root></root>"))
        assertNull(
            UpnpDescription.parse(
                "<?xml version=\"1.0\"?><!DOCTYPE root [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>" +
                    "<root><device><friendlyName>&x;</friendlyName></device></root>"
            )
        )
    }

    @Test
    fun `a router description infers the router kind`() {
        val description = UpnpDescription.parse(
            """
            <root><device>
              <deviceType>urn:schemas-upnp-org:device:InternetGatewayDevice:1</deviceType>
              <friendlyName>Huawei Home Gateway</friendlyName>
            </device></root>
            """.trimIndent()
        )
        val kind = KindInference.infer(
            LanEvidence(
                name = description?.friendlyName.orEmpty(),
                upnpDeviceType = description?.deviceType,
            )
        )
        assertEquals(LanKind.ROUTER, kind)
    }
}
