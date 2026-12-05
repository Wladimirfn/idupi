package com.idupi.app.ui.iducar

import com.idupi.app.data.car.CarRouterSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarIntentRouterTest {

    // --- Prompt builder ------------------------------------------------------

    @Test
    fun `prompt lists every allowed intent with one example shape`() {
        val prompt = IduCarIntentRouter.buildPrompt("llévame al mall")
        listOf(
            "\"intent\":\"route\"",
            "\"destination\"",
            "\"intent\":\"cancel_route\"",
            "\"intent\":\"command\"",
            "\"intent\":\"media\"",
            "\"intent\":\"briefing\"",
            "\"intent\":\"assistant\"",
        ).forEach { fragment ->
            assertTrue("missing $fragment in prompt", prompt.contains(fragment))
        }
    }

    @Test
    fun `prompt derives the command names from the existing command policy`() {
        val prompt = IduCarIntentRouter.buildPrompt("resumen")
        assertEquals(
            listOf("toggle_recording", "read_alerts_summary", "vehicle_briefing"),
            IduCarIntentRouter.commandNames,
        )
        IduCarIntentRouter.commandNames.forEach { name ->
            assertTrue("command name $name not offered", prompt.contains(name))
        }
    }

    @Test
    fun `prompt teaches speech recognition repairs and the assistant escape hatch`() {
        val prompt = IduCarIntentRouter.buildPrompt("llame al mall")
        assertTrue(prompt.contains("llame al mall"))
        assertTrue(prompt.contains("llévame al mall"))
        assertTrue(prompt.contains("llama a mamá"))
        assertTrue(prompt.contains("objeto JSON"))
        assertTrue(prompt.contains("assistant cuando no sea ninguna"))
    }

    @Test
    fun `prompt separates the vehicle briefing command from the alerts briefing`() {
        val prompt = IduCarIntentRouter.buildPrompt("resumen del estado de mi auto")
        assertTrue(
            prompt.contains("- command vehicle_briefing: estado, resumen o diagnóstico del auto."),
        )
        assertTrue(
            prompt.contains(
                "- briefing: solo el resumen de alertas, notificaciones o mensajes; " +
                    "nunca el estado del auto.",
            ),
        )
    }

    @Test
    fun `prompt carries the driver phrase verbatim and nothing cached`() {
        val prompt = IduCarIntentRouter.buildPrompt("  llévame a Presidente Ibáñez 2191, Puerto Montt  ")
        assertTrue(prompt.contains("Frase del conductor: «llévame a Presidente Ibáñez 2191, Puerto Montt»"))
    }

    // --- Valid JSON fixtures -------------------------------------------------

    @Test
    fun `route keeps the destination exactly as the model fixed it`() {
        assertEquals(
            IduCarIntent.Route("Presidente Ibáñez 2191, Puerto Montt"),
            IduCarIntentRouter.parse(
                """{"intent":"route","destination":"Presidente Ibáñez 2191, Puerto Montt"}""",
            ),
        )
    }

    @Test
    fun `code fences and prose around the object are tolerated`() {
        val fenced = """
            Claro, aquí está el JSON:
            ```json
            {"intent":"route","destination":"Osorno"}
            ```
            Listo.
        """.trimIndent()
        assertEquals(IduCarIntent.Route("Osorno"), IduCarIntentRouter.parse(fenced))
        assertEquals(
            IduCarIntent.Briefing,
            IduCarIntentRouter.parse("Respuesta: {\"intent\":\"briefing\"} Eso es todo."),
        )
    }

    @Test
    fun `an enclosing array still yields the first object`() {
        assertEquals(
            IduCarIntent.Briefing,
            IduCarIntentRouter.parse("""[{"intent":"briefing"}]"""),
        )
    }

    @Test
    fun `every simple intent parses`() {
        assertEquals(IduCarIntent.CancelRoute, IduCarIntentRouter.parse("""{"intent":"cancel_route"}"""))
        assertEquals(IduCarIntent.Briefing, IduCarIntentRouter.parse("""{"intent":"briefing"}"""))
        assertEquals(IduCarIntent.Assistant, IduCarIntentRouter.parse("""{"intent":"assistant"}"""))
    }

    @Test
    fun `every deterministic command name maps to the shared command intent`() {
        mapOf(
            "toggle_recording" to CarVoiceCommandIntent.ToggleRecording,
            "read_alerts_summary" to CarVoiceCommandIntent.ReadAlertsSummary,
            "vehicle_briefing" to CarVoiceCommandIntent.VehicleBriefing,
        ).forEach { (name, command) ->
            assertEquals(
                IduCarIntent.Command(command),
                IduCarIntentRouter.parse("""{"intent":"command","name":"$name"}"""),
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
                IduCarIntent.Media(command),
                IduCarIntentRouter.parse("""{"intent":"media","action":"$action"}"""),
            )
        }
    }

    @Test
    fun `intent and action casing is tolerated but destinations stay verbatim`() {
        assertEquals(
            IduCarIntent.Route("Plaza Italia"),
            IduCarIntentRouter.parse("""{"INTENT":"Route","DESTINATION":"Plaza Italia"}"""),
        )
        assertEquals(
            IduCarIntent.Media(WebMediaCommand.NEXT),
            IduCarIntentRouter.parse("""{"intent":"MEDIA","action":"NEXT"}"""),
        )
    }

    @Test
    fun `escaped quotes and braces inside a destination survive`() {
        assertEquals(
            IduCarIntent.Route("Calle \"El Sol\" 12 {norte}"),
            IduCarIntentRouter.parse(
                """{"intent":"route","destination":"Calle \"El Sol\" 12 {norte}"}""",
            ),
        )
    }

    @Test
    fun `extra fields are ignored when the intent is valid`() {
        assertEquals(
            IduCarIntent.Assistant,
            IduCarIntentRouter.parse(
                """{"intent":"assistant","reason":"es una pregunta","confidence":0.8}""",
            ),
        )
    }

    @Test
    fun `the first complete object wins`() {
        assertEquals(
            IduCarIntent.Briefing,
            IduCarIntentRouter.parse(
                """{"intent":"briefing"} {"intent":"route","destination":"Osorno"}""",
            ),
        )
    }

    // --- Invalid fixtures ----------------------------------------------------

    @Test
    fun `garbage and missing payloads return null`() {
        listOf(
            null,
            "",
            "   ",
            "no sé qué hacer",
            "```json\n```",
            "{",
            "{}",
            "null",
            "null null",
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarIntentRouter.parse(raw))
        }
    }

    @Test
    fun `invalid JSON and partial objects return null`() {
        listOf(
            """{"intent":"route","destination":}""",
            """{"intent":"route" } trailing""",
            "{\"intent\":\"route\",\"destination\":\"Osorno\"",
            """{"intent";"route"}""",
            """{intent:route,destination:Osorno}""",
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarIntentRouter.parse(raw))
        }
    }

    @Test
    fun `unknown intents return null`() {
        listOf(
            """{"intent":"teleport"}""",
            """{"intent":"search"}""",
            """{"intent":""}""",
            """{"intent":42}""",
            """{"intent":null}""",
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarIntentRouter.parse(raw))
        }
    }

    @Test
    fun `missing or invalid payload fields return null`() {
        listOf(
            """{"intent":"route"}""",
            """{"intent":"route","destination":""}""",
            """{"intent":"route","destination":"   "}""",
            """{"intent":"route","destination":42}""",
            """{"intent":"route","destination":{"name":"Osorno"}}""",
            """{"intent":"command"}""",
            """{"intent":"command","name":""}""",
            """{"intent":"command","name":"self_destruct"}""",
            """{"intent":"command","name":"Read Alerts Summary"}""",
            """{"intent":"media"}""",
            """{"intent":"media","action":"stop"}""",
            """{"intent":"media","action":"play/pause"}""",
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarIntentRouter.parse(raw))
        }
    }

    @Test
    fun `wrong shapes return null`() {
        listOf(
            "\"route\"",
            """["route","Osorno"]""",
            """{"destination":"Osorno"}""",
        ).forEach { raw ->
            assertNull("expected null for: $raw", IduCarIntentRouter.parse(raw))
        }
    }

    // --- Content-free log ----------------------------------------------------

    @Test
    fun `router log names the intent and source without any words`() {
        assertEquals(
            "intent router: route source=pc elapsedMs=12",
            IduCarIntentRouter.logLine(
                intent = IduCarIntent.Route("Presidente Ibáñez 2191"),
                source = CarRouterSource.PC,
                elapsedMs = 12L,
            ),
        )
        assertEquals(
            "intent router: fallback source=none elapsedMs=0",
            IduCarIntentRouter.logLine(
                intent = null,
                source = CarRouterSource.NONE,
                elapsedMs = -3L,
            ),
        )
        assertEquals(
            "intent router: command source=local elapsedMs=3999",
            IduCarIntentRouter.logLine(
                intent = IduCarIntent.Command(CarVoiceCommandIntent.ReadAlertsSummary),
                source = CarRouterSource.LOCAL,
                elapsedMs = 3_999L,
            ),
        )
        assertEquals(
            "intent router: cancel_route source=pc elapsedMs=1",
            IduCarIntentRouter.logLine(
                intent = IduCarIntent.CancelRoute,
                source = CarRouterSource.PC,
                elapsedMs = 1L,
            ),
        )
        assertEquals(
            "intent router: media source=pc elapsedMs=1",
            IduCarIntentRouter.logLine(
                intent = IduCarIntent.Media(WebMediaCommand.PLAY),
                source = CarRouterSource.PC,
                elapsedMs = 1L,
            ),
        )
    }

    @Test
    fun `router budget clears the observed PC router tail`() {
        // R10g: successful PC answers in the owner's 2.40 drive took
        // 3,938-4,025 ms; the old 4 s budget cut most prompts off.
        assertEquals(6_500L, IduCarIntentRouter.BUDGET_MS)
    }
}
