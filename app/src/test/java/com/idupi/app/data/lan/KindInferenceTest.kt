package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Test

/** Kind rules for the Design's service types and UPnP device types. */
class KindInferenceTest {

    private fun infer(
        services: Set<String> = emptySet(),
        txt: Map<String, String> = emptyMap(),
        upnp: String? = null,
        name: String = "",
        manufacturer: String? = null,
        model: String? = null,
    ) = KindInference.infer(
        LanEvidence(
            name = name,
            services = services,
            txt = txt,
            upnpDeviceType = upnp,
            manufacturer = manufacturer,
            model = model,
        )
    )

    @Test
    fun `lg webos is a tv through its hap txt record`() {
        assertEquals(
            LanKind.TV,
            infer(services = setOf("_hap._tcp"), txt = mapOf("md" to "WEBOS")),
        )
    }

    @Test
    fun `android tv remote and apple tv are tvs`() {
        assertEquals(LanKind.TV, infer(services = setOf("_androidtvremote2._tcp")))
        assertEquals(LanKind.TV, infer(services = setOf("_appletv._tcp")))
    }

    @Test
    fun `cast receivers and fire tv are players`() {
        assertEquals(
            LanKind.PLAYER,
            infer(services = setOf("_googlecast._tcp"), model = "Chromecast"),
        )
        assertEquals(LanKind.PLAYER, infer(services = setOf("_amzn-wplay._tcp")))
    }

    @Test
    fun `airplay is a tv unless the name says audio`() {
        assertEquals(LanKind.TV, infer(services = setOf("_airplay._tcp"), model = "Apple TV"))
        assertEquals(
            LanKind.SPEAKER,
            infer(services = setOf("_airplay._tcp"), model = "HomePod"),
        )
    }

    @Test
    fun `spotify connect and media renderers with audio names are speakers`() {
        assertEquals(LanKind.SPEAKER, infer(services = setOf("_spotify-connect._tcp")))
        assertEquals(
            LanKind.SPEAKER,
            infer(
                upnp = "urn:schemas-upnp-org:device:MediaRenderer:1",
                name = "Sonos One",
            ),
        )
    }

    @Test
    fun `upnp device types route routers and computers`() {
        assertEquals(
            LanKind.ROUTER,
            infer(upnp = "urn:schemas-upnp-org:device:InternetGatewayDevice:1"),
        )
        assertEquals(
            LanKind.COMPUTER,
            infer(upnp = "urn:schemas-upnp-org:device:MediaServer:1"),
        )
    }

    @Test
    fun `names decide when there is only a renderer`() {
        assertEquals(
            LanKind.TV,
            infer(
                upnp = "urn:schemas-upnp-org:device:MediaRenderer:1",
                name = "LG webOS TV E533",
            ),
        )
        assertEquals(
            LanKind.PLAYER,
            infer(
                upnp = "urn:schemas-upnp-org:device:MediaRenderer:1",
                name = "Living Room Box",
            ),
        )
    }

    @Test
    fun `unknown evidence is other`() {
        assertEquals(LanKind.OTHER, infer(name = "Cosa rara"))
        assertEquals(LanKind.TV, infer(name = "TV del salón"))
        assertEquals(LanKind.ROUTER, infer(name = "Huawei Access Point"))
    }

    @Test
    fun `a mac vendor refines the kind when the name is cryptic`() {
        // C3 live case: LG Innotek module, OEM name "XP1GE", AirPlay open.
        val evidence = LanEvidence(
            name = "XP1GE",
            vendor = "LG",
            ports = listOf(7000),
        )
        assertEquals(LanKind.TV, KindInference.infer(evidence))
        // LG without a TV signal stays unresolved instead of guessing.
        assertEquals(
            LanKind.OTHER,
            KindInference.infer(LanEvidence(name = "XP1GE", vendor = "LG")),
        )
        // A non-TV brand does not become a TV by itself.
        assertEquals(
            LanKind.OTHER,
            KindInference.infer(LanEvidence(name = "XP1GE", vendor = "Xiaomi", ports = listOf(7000))),
        )
    }

    @Test
    fun `open local smart-home and peer mdns protocols infer kinds`() {
        assertEquals(LanKind.HUB, infer(services = setOf("_home-assistant._tcp")))
        assertEquals(LanKind.HUB, infer(services = setOf("_hue._tcp")))
        assertEquals(LanKind.LIGHT, infer(services = setOf("_wled._tcp")))
        assertEquals(LanKind.SWITCH, infer(services = setOf("_shelly._tcp"), name = "Shelly Plus 1PM"))
        assertEquals(LanKind.LIGHT, infer(services = setOf("_shelly._tcp"), name = "Shelly Duo Bulb"))
        assertEquals(LanKind.SWITCH, infer(services = setOf("_esphomelib._tcp"), name = "Relay Patio"))
        assertEquals(LanKind.LIGHT, infer(services = setOf("_matter._tcp"), name = "Matter Light Strip"))
        assertEquals(LanKind.COMPUTER, infer(services = setOf("_kdeconnect._tcp"), name = "Workstation"))
    }
}
