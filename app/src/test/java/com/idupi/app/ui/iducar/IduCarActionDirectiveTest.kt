package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarActionDirectiveTest {

    // --- Contract ------------------------------------------------------------

    @Test
    fun `the system instruction lists every action and the exact marker`() {
        val instruction = IduCarActionDirective.SYSTEM_INSTRUCTION

        assertTrue(instruction.contains("ACCION:"))
        listOf(
            "\"intent\":\"route\"",
            "\"destination\"",
            "\"intent\":\"cancel_route\"",
            "\"intent\":\"command\"",
            "\"intent\":\"media\"",
            "\"intent\":\"briefing\"",
            "play|pause|next|previous",
        ).forEach { fragment ->
            assertTrue("missing $fragment", instruction.contains(fragment))
        }
        listOf("toggle_recording", "read_alerts_summary", "vehicle_briefing").forEach { name ->
            assertTrue("missing command $name", instruction.contains(name))
        }
        assertTrue(instruction.contains("never the ACCION line"))
    }

    // --- Valid directives ----------------------------------------------------

    @Test
    fun `a route directive keeps the destination verbatim`() {
        assertEquals(
            IduCarAction.Route("Presidente Ibáñez 2191, Puerto Montt"),
            IduCarActionDirective.parse(
                "ACCION: {\"intent\":\"route\",\"destination\":\"Presidente Ibáñez 2191, Puerto Montt\"}",
            ),
        )
    }

    @Test
    fun `a directive after prose or inside a code fence still parses`() {
        assertEquals(
            IduCarAction.Route("Osorno"),
            IduCarActionDirective.parse(
                """
                Claro, lo llevo.
                ACCION: ```json
                {"intent":"route","destination":"Osorno"}
                ```
                """.trimIndent(),
            ),
        )
        assertEquals(
            IduCarAction.Briefing,
            IduCarActionDirective.parse("ACCION: {\"intent\":\"briefing\"}"),
        )
    }

    @Test
    fun `every simple directive parses`() {
        assertEquals(
            IduCarAction.CancelRoute,
            IduCarActionDirective.parse("""ACCION: {"intent":"cancel_route"}"""),
        )
        assertEquals(
            IduCarAction.Briefing,
            IduCarActionDirective.parse("""ACCION: {"intent":"briefing"}"""),
        )
    }

    @Test
    fun `every command name maps to the shared command intent`() {
        mapOf(
            "toggle_recording" to CarVoiceCommandIntent.ToggleRecording,
            "read_alerts_summary" to CarVoiceCommandIntent.ReadAlertsSummary,
            "vehicle_briefing" to CarVoiceCommandIntent.VehicleBriefing,
        ).forEach { (name, command) ->
            assertEquals(
                IduCarAction.Command(command),
                IduCarActionDirective.parse("""ACCION: {"intent":"command","name":"$name"}"""),
            )
        }
    }

    @Test
    fun `every media action maps to its transport command`() {
        mapOf(
            "play" to WebMediaCommand.PLAY,
            "pause" to WebMediaCommand.PAUSE,
            "next" to WebMediaCommand.NEXT,
            "previous" to WebMediaCommand.PREVIOUS,
        ).forEach { (action, command) ->
            assertEquals(
                IduCarAction.Media(command),
                IduCarActionDirective.parse("""ACCION: {"intent":"media","action":"$action"}"""),
            )
        }
    }

    @Test
    fun `marker case, accents, bold and field casing are tolerated`() {
        assertEquals(
            IduCarAction.Route("Plaza Italia"),
            IduCarActionDirective.parse("""**Acción:** {"INTENT":"Route","DESTINATION":"Plaza Italia"}"""),
        )
        assertEquals(
            IduCarAction.Media(WebMediaCommand.NEXT),
            IduCarActionDirective.parse("""accion: {"intent":"MEDIA","action":"NEXT"}"""),
        )
    }

    @Test
    fun `escaped quotes and braces inside a destination survive`() {
        assertEquals(
            IduCarAction.Route("Calle \"El Sol\" 12 {norte}"),
            IduCarActionDirective.parse(
                "ACCION: {\"intent\":\"route\",\"destination\":\"Calle \\\"El Sol\\\" 12 {norte}\"}",
            ),
        )
    }

    // --- Invalid directives --------------------------------------------------

    @Test
    fun `a plain answer has no directive`() {
        listOf(
            "Son las 10:30.",
            "",
            "   ",
            "Te cuento: mañana llueve.",
        ).forEach { raw ->
            assertNull("expected no directive for: $raw", IduCarActionDirective.parse(raw))
        }
    }

    @Test
    fun `unknown or malformed directives return null`() {
        listOf(
            """ACCION: {"intent":"teleport"}""",
            """ACCION: {"intent":"command","name":"self_destruct"}""",
            """ACCION: {"intent":"route","destination":"  "}""",
            """ACCION: {"intent":"media","action":"stop"}""",
            """ACCION: {intent:route}""",
            """ACCION: no json here""",
            """ACCION: {"intent":"route","destination":"Osorno"}""".replace("ACCION", "ACCION2"),
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarActionDirective.parse(raw))
        }
    }

    // --- Spoken remainder ----------------------------------------------------

    @Test
    fun `the directive line is never part of the spoken text`() {
        assertEquals(
            "Voy hacia el mall.",
            IduCarActionDirective.spokenRemainder(
                "ACCION: {\"intent\":\"route\",\"destination\":\"Mall\"}\nVoy hacia el mall.",
            ),
        )
        assertEquals(
            "",
            IduCarActionDirective.spokenRemainder(
                "ACCION: {\"intent\":\"media\",\"action\":\"play\"}",
            ),
        )
        // An invalid directive is still removed so the marker never reaches TTS.
        assertEquals(
            "No pude hacerlo.",
            IduCarActionDirective.spokenRemainder("ACCION: no sé\nNo pude hacerlo."),
        )
    }

    @Test
    fun `a plain answer is returned unchanged apart from trimming`() {
        assertEquals("Son las 10:30.", IduCarActionDirective.spokenRemainder("  Son las 10:30.  "))
        assertEquals("", IduCarActionDirective.spokenRemainder(null))
    }

    @Test
    fun `a multi-line JSON directive is removed whole`() {
        val answer = """
            ACCION: {
              "intent": "route",
              "destination": "Osorno"
            }
            Listo, te llevo.
        """.trimIndent()

        assertEquals(IduCarAction.Route("Osorno"), IduCarActionDirective.parse(answer))
        assertEquals("Listo, te llevo.", IduCarActionDirective.spokenRemainder(answer))
    }
}
