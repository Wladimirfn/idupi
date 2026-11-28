package com.idupi.app.data.lan.roku

import com.idupi.app.data.lan.LanAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Roku ECP builders and `/query/apps` parsing (T3). */
class RokuProtocolTest {

    private val appsXml = """
        <?xml version="1.0" encoding="UTF-8" ?>
        <apps>
          <app id="12" type="appl" version="2.0.0">Netflix</app>
          <app id="837" type="appl" version="1.0.0">YouTube</app>
          <app id="13" type="appl" version="1.0.0">Prime Video</app>
        </apps>
    """.trimIndent()

    @Test
    fun `key paths cover the supported actions`() {
        assertEquals("PowerOff", RokuProtocol.keyPressPath(LanAction.PowerOff))
        assertEquals("PowerOn", RokuProtocol.keyPressPath(LanAction.PowerOn))
        assertEquals("VolumeUp", RokuProtocol.keyPressPath(LanAction.VolumeUp()))
        assertEquals("VolumeDown", RokuProtocol.keyPressPath(LanAction.VolumeDown()))
        assertEquals("VolumeMute", RokuProtocol.keyPressPath(LanAction.MuteOn))
        assertEquals("VolumeMute", RokuProtocol.keyPressPath(LanAction.MuteOff))
        assertEquals("Home", RokuProtocol.keyPressPath(LanAction.Home))
        assertEquals("Back", RokuProtocol.keyPressPath(LanAction.Back))
        assertEquals("Select", RokuProtocol.keyPressPath(LanAction.Ok))
        assertEquals("Play", RokuProtocol.keyPressPath(LanAction.Play))
        assertEquals("Play", RokuProtocol.keyPressPath(LanAction.Pause))
        assertNull(RokuProtocol.keyPressPath(LanAction.VolumeSet(20)))
        assertNull(RokuProtocol.keyPressPath(LanAction.OpenUrl("https://x")))
    }

    @Test
    fun `urls point at the ecp port`() {
        assertEquals(
            "http://192.168.1.50:8060/keypress/Home",
            RokuProtocol.keyPressUrl("192.168.1.50", "Home"),
        )
        assertEquals("http://192.168.1.50:8060/query/apps", RokuProtocol.appsUrl("192.168.1.50"))
        assertEquals(
            "http://192.168.1.50:8060/launch/837",
            RokuProtocol.launchUrl("192.168.1.50", "837"),
        )
    }

    @Test
    fun `apps xml becomes a catalogue and resolves names`() {
        val apps = RokuProtocol.parseApps(appsXml)
        assertEquals(3, apps.size)
        assertEquals("Netflix", apps[0].name)
        assertEquals("12", apps[0].id)
        assertEquals("837", RokuProtocol.appIdFor("YouTube", apps))
        assertEquals("837", RokuProtocol.appIdFor("you", apps))
        assertEquals("12", RokuProtocol.appIdFor("12", apps))
        assertEquals("13", RokuProtocol.appIdFor("prime", apps))
        assertNull(RokuProtocol.appIdFor("Plex", apps))
        assertEquals(listOf("Netflix", "YouTube", "Prime Video"), RokuProtocol.supportedNames(apps))
    }

    @Test
    fun `malformed apps xml yields an empty catalogue`() {
        assertTrue(RokuProtocol.parseApps("").isEmpty())
        assertTrue(RokuProtocol.parseApps("<apps>").isEmpty())
        assertTrue(RokuProtocol.parseApps("<apps><app>sin id</app></apps>").isEmpty())
    }
}
