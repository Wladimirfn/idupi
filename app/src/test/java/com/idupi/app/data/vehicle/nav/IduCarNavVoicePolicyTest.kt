package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarNavVoicePolicyTest {

    @Test
    fun `llevame a X asks for an own route`() {
        val command = IduCarNavVoicePolicy.match("llévame a Costanera Center")
        assertEquals(IduCarNavVoiceCommand.Navigate("Costanera Center"), command)
    }

    @Test
    fun `the accentless form and other navigation phrasings also match`() {
        assertEquals(
            IduCarNavVoiceCommand.Navigate("aeropuerto"),
            IduCarNavVoicePolicy.match("llevame al aeropuerto"),
        )
        assertEquals(
            IduCarNavVoiceCommand.Navigate("Plaza Italia"),
            IduCarNavVoicePolicy.match("cómo llego a Plaza Italia"),
        )
        assertEquals(
            IduCarNavVoiceCommand.Navigate("mi casa"),
            IduCarNavVoicePolicy.match("navega a mi casa"),
        )
    }

    @Test
    fun `cancel phrases stop the route`() {
        assertEquals(IduCarNavVoiceCommand.Cancel, IduCarNavVoicePolicy.match("cancela la ruta"))
        assertEquals(IduCarNavVoiceCommand.Cancel, IduCarNavVoicePolicy.match("detén la navegación"))
        assertEquals(IduCarNavVoiceCommand.Cancel, IduCarNavVoicePolicy.match("para la navegacion"))
    }

    @Test
    fun `a plain map search is not a route request`() {
        assertNull(IduCarNavVoicePolicy.match("busca farmacia en el mapa"))
        assertNull(IduCarNavVoicePolicy.match("abre el mapa"))
    }

    @Test
    fun `unrelated prompts are not navigation commands`() {
        assertNull(IduCarNavVoicePolicy.match("pon música"))
        assertNull(IduCarNavVoicePolicy.match(""))
    }

    @Test
    fun `reply wording stays neutral Spanish`() {
        assertEquals(
            "Ruta a Costanera: 1,8 km, 6 min. Abriendo Waze.",
            IduCarNavReplyPolicy.routeSummary("Costanera", 1840.0, 312.0),
        )
        assertEquals(
            "Ruta a Rancagua: 87 km, 74 min. Abriendo Waze.",
            IduCarNavReplyPolicy.routeSummary("Rancagua", 87_400.0, 4_400.0),
        )
        assertEquals("No encontré Costanera.", IduCarNavReplyPolicy.notFound("Costanera"))
    }
}
