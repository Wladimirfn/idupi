package com.idupi.app.data.vehicle.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarNavNotificationParserTest {

    private fun parse(
        title: String? = null,
        text: String? = null,
        subText: String? = null,
        bigText: String? = null,
        infoText: String? = null,
        packageName: String = IduCarNavNotificationParser.WAZE_PACKAGE,
        category: String? = "navigation",
    ): IduCarNextTurn? = IduCarNavNotificationParser.parse(
        IduCarNavNotification(
            packageName = packageName,
            category = category,
            title = title,
            text = text,
            subText = subText,
            bigText = bigText,
            infoText = infoText,
            ongoing = true,
        ),
        updatedElapsedMillis = 1_000L,
    )

    private fun requireTurn(
        title: String? = null,
        text: String? = null,
        subText: String? = null,
        bigText: String? = null,
        infoText: String? = null,
        packageName: String = IduCarNavNotificationParser.WAZE_PACKAGE,
    ): IduCarNextTurn {
        val turn = parse(
            title = title,
            text = text,
            subText = subText,
            bigText = bigText,
            infoText = infoText,
            packageName = packageName,
        )
        assertNotNull(turn)
        return turn!!
    }

    // --- Spanish maneuvers ---------------------------------------------------

    @Test
    fun `parses a Spanish left turn with distance and street`() {
        val turn = requireTurn(text = "En 300 m, gira a la izquierda hacia Av. Angelmó")

        assertEquals(IduCarManeuver.LEFT, turn.maneuver)
        assertEquals(300, turn.distanceMeters)
        assertEquals("Av. Angelmó", turn.street)
        assertEquals(IduCarNavSource.WAZE, turn.source)
        assertEquals(1_000L, turn.updatedElapsedMillis)
    }

    @Test
    fun `parses a Spanish right turn with street`() {
        val turn = requireTurn(text = "Gira a la derecha en Calle San Antonio")

        assertEquals(IduCarManeuver.RIGHT, turn.maneuver)
        assertEquals("Calle San Antonio", turn.street)
    }

    @Test
    fun `parses mantente a la izquierda as a slight left`() {
        assertEquals(IduCarManeuver.SLIGHT_LEFT, requireTurn(text = "Mantente a la izquierda").maneuver)
    }

    @Test
    fun `parses ligeramente a la derecha as a slight right`() {
        assertEquals(IduCarManeuver.SLIGHT_RIGHT, requireTurn(text = "Ligeramente a la derecha").maneuver)
    }

    @Test
    fun `parses a sharp left`() {
        assertEquals(IduCarManeuver.SHARP_LEFT, requireTurn(text = "Curva cerrada a la izquierda").maneuver)
    }

    @Test
    fun `parses a sharp right`() {
        assertEquals(IduCarManeuver.SHARP_RIGHT, requireTurn(text = "Curva pronunciada a la derecha").maneuver)
    }

    @Test
    fun `parses a media vuelta as a U-turn`() {
        assertEquals(IduCarManeuver.U_TURN, requireTurn(text = "Haz una media vuelta").maneuver)
    }

    @Test
    fun `parses gira en U as a U-turn`() {
        assertEquals(IduCarManeuver.U_TURN, requireTurn(text = "Gira en U").maneuver)
    }

    @Test
    fun `parses a Spanish roundabout with its exit number`() {
        val turn = requireTurn(text = "En la rotonda, toma la tercera salida hacia Av. Colón")

        assertEquals(IduCarManeuver.ROUNDABOUT, turn.maneuver)
        assertEquals(3, turn.roundaboutExit)
        assertEquals("Av. Colón", turn.street)
    }

    @Test
    fun `parses incorporate as merge`() {
        assertEquals(IduCarManeuver.MERGE, requireTurn(text = "Incorpórate a la autopista").maneuver)
    }

    @Test
    fun `parses incorporación as merge`() {
        assertEquals(IduCarManeuver.MERGE, requireTurn(text = "Incorporación a la autopista").maneuver)
    }

    @Test
    fun `parses a fork left`() {
        assertEquals(IduCarManeuver.FORK_LEFT, requireTurn(text = "Bifurcación a la izquierda").maneuver)
    }

    @Test
    fun `parses a fork right`() {
        assertEquals(IduCarManeuver.FORK_RIGHT, requireTurn(text = "Bifurcación a la derecha").maneuver)
    }

    @Test
    fun `parses straight with a street`() {
        val turn = requireTurn(text = "Continúa recto por Av. Brasil")

        assertEquals(IduCarManeuver.STRAIGHT, turn.maneuver)
        assertEquals("Av. Brasil", turn.street)
    }

    @Test
    fun `parses arrival`() {
        assertEquals(IduCarManeuver.ARRIVE, requireTurn(text = "Has llegado a tu destino").maneuver)
    }

    // --- English maneuvers ---------------------------------------------------

    @Test
    fun `parses an English left turn onto a street`() {
        val turn = requireTurn(text = "Turn left onto Main Street")

        assertEquals(IduCarManeuver.LEFT, turn.maneuver)
        assertEquals("Main Street", turn.street)
    }

    @Test
    fun `parses an English right turn on a street`() {
        val turn = requireTurn(text = "Turn right on Oak Avenue")

        assertEquals(IduCarManeuver.RIGHT, turn.maneuver)
        assertEquals("Oak Avenue", turn.street)
    }

    @Test
    fun `parses keep left as a slight left`() {
        assertEquals(IduCarManeuver.SLIGHT_LEFT, requireTurn(text = "Keep left").maneuver)
    }

    @Test
    fun `parses slight right`() {
        assertEquals(IduCarManeuver.SLIGHT_RIGHT, requireTurn(text = "Slight right").maneuver)
    }

    @Test
    fun `parses sharp left`() {
        assertEquals(IduCarManeuver.SHARP_LEFT, requireTurn(text = "Sharp left").maneuver)
    }

    @Test
    fun `parses sharp right with distance`() {
        val turn = requireTurn(text = "Sharp right in 200 m")

        assertEquals(IduCarManeuver.SHARP_RIGHT, turn.maneuver)
        assertEquals(200, turn.distanceMeters)
    }

    @Test
    fun `parses an English U-turn`() {
        assertEquals(IduCarManeuver.U_TURN, requireTurn(text = "Make a U-turn").maneuver)
    }

    @Test
    fun `parses an English roundabout exit and street`() {
        val turn = requireTurn(text = "At the roundabout, take the 2nd exit onto Harbor Road")

        assertEquals(IduCarManeuver.ROUNDABOUT, turn.maneuver)
        assertEquals(2, turn.roundaboutExit)
        assertEquals("Harbor Road", turn.street)
    }

    @Test
    fun `parses merge onto a highway`() {
        val turn = requireTurn(text = "Merge onto I-5 North")

        assertEquals(IduCarManeuver.MERGE, turn.maneuver)
        assertEquals("I-5 North", turn.street)
    }

    @Test
    fun `parses keep right at the fork as a fork right`() {
        assertEquals(
            IduCarManeuver.FORK_RIGHT,
            requireTurn(text = "Keep right at the fork").maneuver,
        )
    }

    @Test
    fun `parses keep left at the fork as a fork left`() {
        assertEquals(
            IduCarManeuver.FORK_LEFT,
            requireTurn(text = "Keep left at the fork").maneuver,
        )
    }

    @Test
    fun `parses continue straight`() {
        assertEquals(IduCarManeuver.STRAIGHT, requireTurn(text = "Continue straight").maneuver)
    }

    @Test
    fun `parses an English arrival`() {
        assertEquals(
            IduCarManeuver.ARRIVE,
            requireTurn(text = "You have arrived at your destination").maneuver,
        )
    }

    // --- Distances -----------------------------------------------------------

    @Test
    fun `parses metres`() {
        assertEquals(300, requireTurn(text = "En 300 m, gira a la izquierda").distanceMeters)
    }

    @Test
    fun `parses kilometres with a comma`() {
        assertEquals(1_200, requireTurn(text = "En 1,2 km, gira a la izquierda").distanceMeters)
    }

    @Test
    fun `parses kilometres with a dot`() {
        assertEquals(1_200, requireTurn(text = "In 1.2 km, turn left").distanceMeters)
    }

    @Test
    fun `parses a half kilometre with a comma`() {
        assertEquals(500, requireTurn(text = "En 0,5 km, gira a la derecha").distanceMeters)
    }

    @Test
    fun `parses Spanish metros`() {
        assertEquals(150, requireTurn(text = "Gira a la izquierda en 150 metros").distanceMeters)
    }

    @Test
    fun `parses Spanish kilómetros`() {
        assertEquals(2_000, requireTurn(text = "Gira a la derecha en 2 kilómetros").distanceMeters)
    }

    @Test
    fun `parses Spanish metres with a thousands dot`() {
        assertEquals(
            1_200,
            requireTurn(text = "Gira a la izquierda en 1.200 m").distanceMeters,
        )
    }

    @Test
    fun `converts miles to metres`() {
        assertEquals(483, requireTurn(text = "In 0.3 mi, turn right").distanceMeters)
    }

    @Test
    fun `converts feet to metres`() {
        assertEquals(152, requireTurn(text = "In 500 ft, turn left").distanceMeters)
    }

    @Test
    fun `distance without a maneuver is unknown rather than null`() {
        val turn = requireTurn(text = "En 300 m hay tráfico")

        assertEquals(IduCarManeuver.UNKNOWN, turn.maneuver)
        assertEquals(300, turn.distanceMeters)
    }

    // --- Roundabout exits ----------------------------------------------------

    @Test
    fun `parses the feminine ordinal exit notation`() {
        assertEquals(
            4,
            requireTurn(text = "En la rotonda, toma la 4.ª salida").roundaboutExit,
        )
    }

    @Test
    fun `parses salida followed by a number`() {
        assertEquals(
            5,
            requireTurn(text = "En la glorieta, toma la salida 5").roundaboutExit,
        )
    }

    @Test
    fun `parses an English ordinal exit`() {
        assertEquals(
            4,
            requireTurn(text = "At the roundabout, take the 4th exit").roundaboutExit,
        )
    }

    @Test
    fun `parses a Spanish written exit number`() {
        assertEquals(
            4,
            requireTurn(text = "En la rotonda, toma la cuarta salida").roundaboutExit,
        )
    }

    // --- Rejections and sources ---------------------------------------------

    @Test
    fun `a running message without distance or maneuver is not guidance`() {
        assertNull(parse(text = "Waze se está ejecutando"))
    }

    @Test
    fun `an unknown package is not parsed`() {
        assertNull(
            parse(
                text = "En 300 m, gira a la izquierda",
                packageName = "com.example.music",
            ),
        )
    }

    @Test
    fun `Google Maps maps to its own source`() {
        val turn = requireTurn(
            text = "In 300 m, turn left onto Main Street",
            packageName = IduCarNavNotificationParser.GOOGLE_MAPS_PACKAGE,
        )

        assertEquals(IduCarNavSource.GOOGLE_MAPS, turn.source)
    }

    @Test
    fun `a street-only field supplies the street extraction`() {
        val turn = requireTurn(
            title = "En 300 m",
            text = "Gira a la izquierda",
            subText = "hacia Av. Los Leones",
        )

        assertEquals("Av. Los Leones", turn.street)
    }

    @Test
    fun `keeps the street accents from the original text`() {
        val turn = requireTurn(text = "Gira a la derecha hacia Av. España")

        assertEquals("Av. España", turn.street)
    }

    @Test
    fun `bigText is scanned when the other fields are empty`() {
        val turn = requireTurn(bigText = "En 1,5 km, gira a la izquierda hacia Av. Grecia")

        assertEquals(IduCarManeuver.LEFT, turn.maneuver)
        assertEquals(1_500, turn.distanceMeters)
        assertTrue(turn.street == "Av. Grecia")
    }
}
