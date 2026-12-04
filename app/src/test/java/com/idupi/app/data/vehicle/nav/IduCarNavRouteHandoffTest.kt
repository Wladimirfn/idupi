package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
    fun `reads only the first non blank line`() {
        assertEquals("Maipú", IduCarNavRouteHandoff.parse("\n  RUTA: Maipú\nAhora abro Waze."))
    }

    @Test
    fun `rejects a normal spoken reply`() {
        assertNull(IduCarNavRouteHandoff.parse("La ruta es larga, mejor sal temprano."))
        assertNull(IduCarNavRouteHandoff.parse(""))
        assertNull(IduCarNavRouteHandoff.parse("RUTA:"))
    }

    @Test
    fun `system instruction is neutral Spanish`() {
        assertEquals(
            "Si el usuario pide ir a un lugar, responde exactamente: RUTA: <lugar>.",
            IduCarNavRouteHandoff.SYSTEM_INSTRUCTION,
        )
    }
}
