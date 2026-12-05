package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CarVoiceCommandIntentParserTest {

    @Test
    fun `recording phrases are recognized with accents and extra words`() {
        assertEquals(
            CarVoiceCommandIntent.ToggleRecording,
            CarVoiceCommandIntentParser.parse("IDUPI, graba una nota por favor"),
        )
        assertEquals(
            CarVoiceCommandIntent.ToggleRecording,
            CarVoiceCommandIntentParser.parse("DETÉN LA GRABACIÓN"),
        )
        assertEquals(
            CarVoiceCommandIntent.ToggleRecording,
            CarVoiceCommandIntentParser.parse("grabar nota"),
        )
        assertEquals(
            CarVoiceCommandIntent.ToggleRecording,
            CarVoiceCommandIntentParser.parse("¿Puedes detener la grabación ahora?"),
        )
    }

    @Test
    fun `alerts summary phrases are recognized`() {
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("Dame el resumen."),
        )
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("léeme las alertas"),
        )
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("resumen"),
        )
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("resumen de alertas"),
        )
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("léeme las notificaciones"),
        )
        assertEquals(
            CarVoiceCommandIntent.ReadAlertsSummary,
            CarVoiceCommandIntentParser.parse("lee los mensajes"),
        )
    }

    @Test
    fun `vehicle briefing phrases are recognized`() {
        assertEquals(
            CarVoiceCommandIntent.VehicleBriefing,
            CarVoiceCommandIntentParser.parse("¿Cómo está mi auto?"),
        )
        assertEquals(
            CarVoiceCommandIntent.VehicleBriefing,
            CarVoiceCommandIntentParser.parse("estado del auto"),
        )
        assertEquals(
            CarVoiceCommandIntent.VehicleBriefing,
            CarVoiceCommandIntentParser.parse("informe del auto, por favor"),
        )
    }

    @Test
    fun `vehicle noun plus status cue always beats alert wording`() {
        listOf(
            "dame un resumen del estado de mi auto",
            "resumen de mi carro",
            "¿cómo está el vehículo?",
            "estado del Suzuki",
            "haz un diagnóstico del auto",
            "revisa la camioneta",
            "salud del celerio",
        ).forEach { phrase ->
            assertEquals(
                "expected vehicle briefing for: $phrase",
                CarVoiceCommandIntent.VehicleBriefing,
                CarVoiceCommandIntentParser.parse(phrase),
            )
        }
    }

    @Test
    fun `recording wins when several commands appear`() {
        assertEquals(
            CarVoiceCommandIntent.ToggleRecording,
            CarVoiceCommandIntentParser.parse("graba una nota y dame el resumen"),
        )
    }

    @Test
    fun `unrelated speech goes to the general assistant`() {
        assertNull(CarVoiceCommandIntentParser.parse("pon música en YouTube"))
        assertNull(CarVoiceCommandIntentParser.parse("llévame al mall"))
        // R10g: a message verb is not a request to read the inbox aloud.
        assertNull(CarVoiceCommandIntentParser.parse("manda un mensaje a mamá"))
        assertNull(CarVoiceCommandIntentParser.parse(""))
        assertNull(CarVoiceCommandIntentParser.parse("   "))
    }
}
