package com.idupi.app.data.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The common action vocabulary, wire names and Spanish phrases (T1). */
class LanActionTest {

    @Test
    fun `parses the short Spanish commands`() {
        assertEquals(LanAction.PowerOff, LanAction.parse("apaga"))
        assertEquals(LanAction.PowerOff, LanAction.parse("apágala"))
        assertEquals(LanAction.PowerOff, LanAction.parse("apaga la tele"))
        assertEquals(LanAction.PowerOn, LanAction.parse("enciende"))
        assertEquals(LanAction.PowerOn, LanAction.parse("prende la tele"))
        assertEquals(LanAction.VolumeUp(), LanAction.parse("sube"))
        assertEquals(LanAction.VolumeUp(), LanAction.parse("sube el volumen"))
        assertEquals(LanAction.VolumeDown(), LanAction.parse("baja el volumen"))
        assertEquals(LanAction.MuteOn, LanAction.parse("silencia"))
        assertEquals(LanAction.MuteOn, LanAction.parse("silenciar"))
        assertEquals(LanAction.MuteOff, LanAction.parse("activa el sonido"))
    }

    @Test
    fun `parses the volume value`() {
        assertEquals(LanAction.VolumeSet(30), LanAction.parse("volumen 30"))
        assertEquals(LanAction.VolumeSet(80), LanAction.parse("volumen al 80"))
        assertEquals(LanAction.VolumeSet(45), LanAction.parse("volume_set", "45"))
        assertEquals(LanAction.VolumeSet(0), LanAction.parse("volumen 0"))
        assertNull(LanAction.parse("volumen 101"))
        assertNull(LanAction.parse("volumen mucho"))
        assertNull(LanAction.parse("volume_set", "mucho"))
    }

    @Test
    fun `parses launch app and url`() {
        assertEquals(LanAction.Launch("YouTube"), LanAction.parse("abre YouTube"))
        assertEquals(LanAction.Launch("netflix"), LanAction.parse("lanza netflix"))
        assertEquals(LanAction.Launch("netflix"), LanAction.parse("launch", "netflix"))
        assertEquals(
            LanAction.OpenUrl("https://idupi.example/x"),
            LanAction.parse("abre https://idupi.example/x"),
        )
        assertEquals(
            LanAction.OpenUrl("https://idupi.example/y"),
            LanAction.parse("open_url", "https://idupi.example/y"),
        )
        assertEquals(LanAction.Input("hdmi2"), LanAction.parse("entrada hdmi2"))
        assertEquals(LanAction.Input("hdmi2"), LanAction.parse("input", "hdmi2"))
    }

    @Test
    fun `parses keys and their wire form`() {
        assertEquals(LanAction.Home, LanAction.parse("home"))
        assertEquals(LanAction.Home, LanAction.parse("inicio"))
        assertEquals(LanAction.Home, LanAction.parse("key", "home"))
        assertEquals(LanAction.Back, LanAction.parse("atrás"))
        assertEquals(LanAction.Up, LanAction.parse("arriba"))
        assertEquals(LanAction.Down, LanAction.parse("abajo"))
        assertEquals(LanAction.Left, LanAction.parse("izquierda"))
        assertEquals(LanAction.Right, LanAction.parse("derecha"))
        assertEquals(LanAction.Ok, LanAction.parse("ok"))
        assertEquals(LanAction.Play, LanAction.parse("reproducir"))
        assertEquals(LanAction.Pause, LanAction.parse("pausar"))
        assertEquals(LanAction.Menu, LanAction.parse("menú"))
        assertEquals(LanAction.Info, LanAction.parse("información"))
    }

    @Test
    fun `parses mute with an explicit value`() {
        assertEquals(LanAction.MuteOn, LanAction.parse("mute", "on"))
        assertEquals(LanAction.MuteOff, LanAction.parse("mute", "off"))
        assertEquals(LanAction.MuteOn, LanAction.parse("silenciar"))
        assertNull(LanAction.parse("mute", "a veces"))
    }

    @Test
    fun `wire names match the server vocabulary`() {
        assertEquals("power_off", LanAction.PowerOff.wireName())
        assertEquals("power_on", LanAction.PowerOn.wireName())
        assertEquals("volume_up", LanAction.VolumeUp().wireName())
        assertEquals("volume_set", LanAction.VolumeSet(10).wireName())
        assertEquals("mute_on", LanAction.MuteOn.wireName())
        assertEquals("key_home", LanAction.Home.wireName())
        assertEquals("launch", LanAction.Launch("x").wireName())
        assertEquals("open_url", LanAction.OpenUrl("x").wireName())
        assertEquals("input", LanAction.Input("x").wireName())
        assertEquals("info", LanAction.Info.wireName())
    }

    @Test
    fun `parses volume steps get and the a-phrase`() {
        assertEquals(LanAction.VolumeSet(15), LanAction.parse("volumen a 15"))
        assertEquals(LanAction.VolumeUp(5), LanAction.parse("sube 5"))
        assertEquals(LanAction.VolumeUp(3), LanAction.parse("sube 3 pasos"))
        assertEquals(LanAction.VolumeDown(3), LanAction.parse("baja 3 pasos"))
        assertEquals(LanAction.VolumeUp(5), LanAction.parse("volume_up", "5"))
        assertEquals(LanAction.VolumeDown(2), LanAction.parse("volume_down", "2"))
        assertEquals(LanAction.VolumeGet, LanAction.parse("cuál es el volumen"))
        assertEquals(LanAction.VolumeGet, LanAction.parse("volume_get"))
        assertEquals("volume_get", LanAction.VolumeGet.wireName())
        assertNull(LanAction.parse("volume_up", "0"))
        assertNull(LanAction.parse("volume_up", "51"))
    }

    @Test
    fun `refuses unknown text and empty values`() {
        assertNull(LanAction.parse(""))
        assertNull(LanAction.parse("haz magia"))
        assertNull(LanAction.parse("launch"))
        assertNull(LanAction.parse("open_url"))
        assertEquals(LanAction.PowerOff, LanAction.parse("power_off", "ignored"))
    }

    @Test
    fun `parses the tv search and phone-typed text`() {
        assertEquals(LanAction.TvSearch, LanAction.parse("buscar"))
        assertEquals(LanAction.TvSearch, LanAction.parse("busca"))
        assertEquals(LanAction.TvSearch, LanAction.parse("search"))
        assertEquals(LanAction.SendText("hola mundo"), LanAction.parse("escribe hola mundo"))
        assertEquals(LanAction.SendText("hola"), LanAction.parse("text", "hola"))
        assertNull(LanAction.parse("text", ""))
        assertNull(LanAction.parse("escribe   "))
        assertEquals("key_search", LanAction.TvSearch.wireName())
        assertEquals("send_text", LanAction.SendText("x").wireName())
    }
}
