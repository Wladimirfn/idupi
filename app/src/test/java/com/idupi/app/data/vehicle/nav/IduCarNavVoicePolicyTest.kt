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
    fun `every supported navigation verb matches`() {
        val cases = listOf(
            "llévame a Costanera Center" to "Costanera Center",
            "llevame a Costanera Center" to "Costanera Center",
            "lleva me al aeropuerto" to "aeropuerto",
            "quiero ir a la playa" to "la playa",
            "vamos a Providencia" to "Providencia",
            "ir a Ñuñoa" to "Ñuñoa",
            "cómo llego a Plaza Italia" to "Plaza Italia",
            "como llegar a Plaza Italia" to "Plaza Italia",
            "navega a mi casa" to "mi casa",
            "navegar a mi casa" to "mi casa",
            "ruta a Valparaíso" to "Valparaíso",
            "ruta hacia Valparaíso" to "Valparaíso",
            "dirígeme a Costanera" to "Costanera",
            "guíame a Costanera" to "Costanera",
            "take me to Costanera Center" to "Costanera Center",
            "navigate to Costanera Center" to "Costanera Center",
        )
        cases.forEach { (phrase, place) ->
            assertEquals(
                phrase,
                IduCarNavVoiceCommand.Navigate(place),
                IduCarNavVoicePolicy.match(phrase),
            )
        }
    }

    @Test
    fun `speech recognition variants still ask for an own route`() {
        val cases = listOf(
            "llame al mall costanera puerto montt" to "mall costanera puerto montt",
            "llame a la playa" to "playa",
            "llame a Osorno" to "Osorno",
            "lléveme a Temuco" to "Temuco",
            "lleveme a Temuco" to "Temuco",
            "llévanos a Valparaíso" to "Valparaíso",
            "llevarme a Osorno" to "Osorno",
            "yévame a Costanera" to "Costanera",
            "voy a Providencia" to "Providencia",
            "quiero ir a la playa" to "la playa",
            "dónde queda el mall" to "el mall",
            "dónde está Puerto Montt" to "Puerto Montt",
        )
        cases.forEach { (phrase, place) ->
            assertEquals(
                phrase,
                IduCarNavVoiceCommand.Navigate(place),
                IduCarNavVoicePolicy.match(phrase),
            )
        }
    }

    @Test
    fun `call commands and questions stay out of navigation`() {
        assertNull(IduCarNavVoicePolicy.match("llama a mamá"))
        assertNull(IduCarNavVoicePolicy.match("llama a Juan"))
        assertNull(IduCarNavVoicePolicy.match("qué hora es"))
    }

    @Test
    fun `leading fillers and mixed case are tolerated`() {
        assertEquals(
            IduCarNavVoiceCommand.Navigate("Costanera"),
            IduCarNavVoicePolicy.match("Oye, por favor llévame a Costanera"),
        )
        assertEquals(
            IduCarNavVoiceCommand.Navigate("Costanera"),
            IduCarNavVoicePolicy.match("IDUPI llévame a Costanera"),
        )
        assertEquals(
            IduCarNavVoiceCommand.Navigate("Costanera"),
            IduCarNavVoicePolicy.match("¿Cómo llego a Costanera?"),
        )
        assertEquals(
            IduCarNavVoiceCommand.Navigate("Costanera"),
            IduCarNavVoicePolicy.match("llévame a Costanera por favor"),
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
        assertEquals("Buscando Costanera en Waze.", IduCarNavReplyPolicy.searchingInWaze("Costanera"))
        assertEquals("Abriendo Waze hacia Costanera.", IduCarNavReplyPolicy.wazeOnly("Costanera"))
    }
}
