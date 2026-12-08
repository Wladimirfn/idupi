package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarNavRouteHandoffTest {

    @Test
    fun `parses the route directive`() {
        assertEquals("Costanera Center", IduCarNavRouteHandoff.parse("RUTA: Costanera Center"))
    }

    @Test
    fun `is case insensitive and trims decoration`() {
        assertEquals("Plaza Italia", IduCarNavRouteHandoff.parse("ruta: Plaza Italia"))
        assertEquals("Valparaíso", IduCarNavRouteHandoff.parse("RUTA: - Valparaíso."))
        assertEquals("Maipú", IduCarNavRouteHandoff.parse("RUTA: «Maipú»"))
    }

    @Test
    fun `accepts a hyphen separator after the prefix`() {
        assertEquals("Osorno", IduCarNavRouteHandoff.parse("RUTA - Osorno"))
        assertEquals("Temuco", IduCarNavRouteHandoff.parse("Ruta - Temuco."))
        assertEquals("mall", IduCarNavRouteHandoff.parse("RUTA—mall"))
    }

    @Test
    fun `accepts leading whitespace and quotes around the directive`() {
        assertEquals("Osorno", IduCarNavRouteHandoff.parse("   RUTA: Osorno"))
        assertEquals("Osorno", IduCarNavRouteHandoff.parse("\"RUTA: Osorno\""))
        assertEquals("Temuco", IduCarNavRouteHandoff.parse("«ruta - Temuco»"))
        assertEquals("Maipú", IduCarNavRouteHandoff.parse("- RUTA: Maipú"))
    }

    @Test
    fun `reads only the first non blank line`() {
        assertEquals("Maipú", IduCarNavRouteHandoff.parse("\n  RUTA: Maipú\nAhora abro Waze."))
    }

    @Test
    fun `rejects a normal spoken reply`() {
        assertNull(IduCarNavRouteHandoff.parse("La ruta es larga, mejor sal temprano."))
        assertNull(IduCarNavRouteHandoff.parse("Ruta al sur, sin apuro."))
        assertNull(IduCarNavRouteHandoff.parse(""))
        assertNull(IduCarNavRouteHandoff.parse("RUTA:"))
        assertNull(IduCarNavRouteHandoff.parse("RUTA -"))
    }

    @Test
    fun `system instruction teaches destinations and stays short`() {
        val instruction = IduCarNavRouteHandoff.SYSTEM_INSTRUCTION
        assertTrue(instruction.contains("RUTA: <lugar>"))
        assertTrue(instruction.contains("quiero ir a Osorno"))
        assertTrue(instruction.contains("RUTA: Osorno"))
        assertTrue(instruction.contains("llévame al mall"))
        assertTrue(instruction.contains("RUTA: mall"))
        assertTrue(instruction.contains("cómo llego a Temuco"))
        assertTrue(instruction.contains("RUTA: Temuco"))
        assertTrue(instruction.contains("qué hora es"))
        assertTrue("the system line must stay under 400 characters", instruction.length < 400)
    }
}
