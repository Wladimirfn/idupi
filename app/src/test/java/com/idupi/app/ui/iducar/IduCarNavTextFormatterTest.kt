package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarManeuver
import com.idupi.app.data.vehicle.nav.IduCarNavSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class IduCarNavTextFormatterTest {

    @Test
    fun `metres are shown whole below one kilometre`() {
        assertEquals("350 m", IduCarNavTextFormatter.distanceText(350))
        assertEquals("999 m", IduCarNavTextFormatter.distanceText(999))
        assertEquals("0 m", IduCarNavTextFormatter.distanceText(0))
    }

    @Test
    fun `kilometres use the Spanish decimal comma`() {
        assertEquals("1,2 km", IduCarNavTextFormatter.distanceText(1_200))
        assertEquals("1,3 km", IduCarNavTextFormatter.distanceText(1_250))
        assertEquals("2,5 km", IduCarNavTextFormatter.distanceText(2_540))
    }

    @Test
    fun `whole kilometres drop the decimals`() {
        assertEquals("1 km", IduCarNavTextFormatter.distanceText(1_000))
        assertEquals("2 km", IduCarNavTextFormatter.distanceText(1_999))
    }

    @Test
    fun `no distance has no text`() {
        assertNull(IduCarNavTextFormatter.distanceText(null))
    }

    @Test
    fun `source captions name the provider`() {
        assertEquals("Waze", IduCarNavTextFormatter.sourceCaption(IduCarNavSource.WAZE))
        assertEquals(
            "Google Maps",
            IduCarNavTextFormatter.sourceCaption(IduCarNavSource.GOOGLE_MAPS),
        )
        assertEquals(
            "Ruta IDUCar",
            IduCarNavTextFormatter.sourceCaption(IduCarNavSource.IDUCAR_ROUTE),
        )
    }

    @Test
    fun `maneuver captions are neutral Spanish`() {
        assertEquals(
            "Gira a la izquierda",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.LEFT),
        )
        assertEquals(
            "Da la vuelta",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.U_TURN),
        )
        assertEquals(
            "Continúa recto",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.STRAIGHT),
        )
        assertEquals(
            "Llegada",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.ARRIVE),
        )
    }

    @Test
    fun `the roundabout caption carries the exit number`() {
        assertEquals(
            "Rotonda, salida 3",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.ROUNDABOUT, roundaboutExit = 3),
        )
        assertEquals(
            "Rotonda",
            IduCarNavTextFormatter.maneuverCaption(IduCarManeuver.ROUNDABOUT, roundaboutExit = null),
        )
    }
}
