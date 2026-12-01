package com.idupi.app.data.inbox.ai

import com.idupi.app.data.phone.control.CommandOutcome
import com.idupi.app.data.phone.control.GlobalAction
import com.idupi.app.data.phone.control.PhoneCommand
import com.idupi.app.data.phone.control.SystemAction
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.ShellTopic
import java.util.Calendar
import java.util.TimeZone
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePhoneActionPolicyTest {

    @Test
    fun `matches direct Spanish hardware, shell, media, app, and info commands`() {
        val torchOn = OfflinePhoneActionPolicy.matchDirectCommand("Por favor prende la linterna")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.TORCH, "on"),
            torchOn?.command,
        )

        val torchOff = OfflinePhoneActionPolicy.matchDirectCommand("apaga la linterna")
        assertEquals("off", (torchOff?.command as? PhoneCommand.SystemControl)?.value)

        val volPct = OfflinePhoneActionPolicy.matchDirectCommand("pon el volumen al 65%")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.VOLUME, "65", stream = "media"),
            volPct?.command,
        )

        val volUp = OfflinePhoneActionPolicy.matchDirectCommand("sube el volumen de la alarma")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.VOLUME, "up", stream = "alarm"),
            volUp?.command,
        )

        val silent = OfflinePhoneActionPolicy.matchDirectCommand("pon el teléfono en silencio")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.RINGER, "silent"),
            silent?.command,
        )

        val nextSong = OfflinePhoneActionPolicy.matchDirectCommand("siguiente canción")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA, "next"),
            nextSong?.command,
        )

        val wifiOff = OfflinePhoneActionPolicy.matchDirectCommand("apaga el Wi-Fi")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.WIFI, "off"),
            wifiOff?.command,
        )

        val btOn = OfflinePhoneActionPolicy.matchDirectCommand("activa el bluetooth")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.BLUETOOTH, "on"),
            btOn?.command,
        )

        val brightness = OfflinePhoneActionPolicy.matchDirectCommand("pon el brillo al 40%")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.BRIGHTNESS, "40"),
            brightness?.command,
        )

        val battery = OfflinePhoneActionPolicy.matchDirectCommand("¿Cuánta batería tengo?")
        assertEquals(
            PhoneCommand.Shell("local-offline", null, ShellOperation.Info(ShellTopic.BATTERY)),
            battery?.command,
        )

        val ram = OfflinePhoneActionPolicy.matchDirectCommand("¿Cuánta RAM libre tengo?")
        assertEquals(
            PhoneCommand.Shell("local-offline", null, ShellOperation.Info(ShellTopic.MEMORY)),
            ram?.command,
        )

        val trim = OfflinePhoneActionPolicy.matchDirectCommand("limpia el caché del teléfono")
        assertEquals(
            PhoneCommand.Shell("local-offline", null, ShellOperation.TrimCaches),
            trim?.command,
        )

        val openApp = OfflinePhoneActionPolicy.matchDirectCommand("abre WhatsApp")
        assertEquals(
            PhoneCommand.OpenApp("local-offline", null, "whatsapp"),
            openApp?.command,
        )

        val home = OfflinePhoneActionPolicy.matchDirectCommand("volver al inicio")
        assertEquals(
            PhoneCommand.Global("local-offline", null, GlobalAction.HOME),
            home?.command,
        )

        assertNull(OfflinePhoneActionPolicy.matchDirectCommand("¿Quién me escribió hace un rato?"))
    }

    @Test
    fun `parses allowlisted LLM ACCION lines and blocks destructive or unknown commands`() {
        val valid = OfflinePhoneActionPolicy.parseModelActionAndReply(
            """
            <think>El usuario dice que está oscuro.</think>
            ACCION: linterna on
            RESPUESTA: Enciendo la linterna ahora mismo.
            """.trimIndent(),
        )
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.TORCH, "on"),
            valid.action?.command,
        )
        assertEquals("Enciendo la linterna ahora mismo.", valid.reply)

        val openSpotify = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "ACCION: abrir Spotify\nRESPUESTA: Abriendo Spotify.",
        )
        assertEquals(
            PhoneCommand.OpenApp("local-offline", null, "Spotify"),
            openSpotify.action?.command,
        )

        val destructive = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "ACCION: uninstall com.whatsapp\nRESPUESTA: No puedo desinstalar apps sin conexión.",
        )
        assertNull(destructive.action)
        assertEquals("No puedo desinstalar apps sin conexión.", destructive.reply)

        val conversational = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "ACCION: ninguna\nRESPUESTA: Tienes un aviso reciente de Ana sobre las llaves.",
        )
        assertNull(conversational.action)
        assertEquals("Tienes un aviso reciente de Ana sobre las llaves.", conversational.reply)
    }

    @Test
    fun `formats system state TSV and failures into natural Spanish for bubble and TTS`() {
        val stateCmd = PhoneCommand.SystemControl("local-offline", null, SystemAction.STATE)
        val tsv = "torch\toff\nvolumeMedia\t50%\nringer\tvibrate\nwifi\ton\nbluetooth\toff\nbrightness\t45%"
        val formatted = OfflinePhoneActionPolicy.formatCommandOutcome(
            stateCmd,
            CommandOutcome.success(buildJsonObject { put("text", tsv) }),
        )
        assertTrue(formatted.contains("Volumen multimedia 50%"))
        assertTrue(formatted.contains("timbre en vibración"))
        assertTrue(formatted.contains("Wi-Fi activado"))
        assertTrue(formatted.contains("Bluetooth desactivado"))

        val failed = OfflinePhoneActionPolicy.formatCommandOutcome(
            stateCmd,
            CommandOutcome.failure("Puente shell no disponible."),
        )
        assertEquals("Puente shell no disponible.", failed)
    }

    @Test
    fun `answers direct local date and time questions offline without hijacking scheduled or relative queries`() {
        val tz = TimeZone.getTimeZone("America/Santiago")
        val cal = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 1, 10, 55, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val millis = cal.timeInMillis

        val dateReply = OfflinePhoneActionPolicy.matchLocalInfoReply("¿Qué día es hoy?", millis, tz)
        assertNotNull(dateReply)
        assertTrue(dateReply!!.startsWith("Hoy es "))
        assertTrue(dateReply.contains("1 de diciembre de 2026"))

        val timeReply = OfflinePhoneActionPolicy.matchLocalInfoReply("Dime qué hora es", millis, tz)
        assertEquals("Son las 10:55.", timeReply)
        assertEquals("Son las 10:55.", OfflinePhoneActionPolicy.matchLocalInfoReply("Dime la hora por favor", millis, tz))

        val bothReply = OfflinePhoneActionPolicy.matchLocalInfoReply("¿Qué fecha y hora es?", millis, tz)
        assertNotNull(bothReply)
        assertTrue(bothReply!!.contains("1 de diciembre de 2026"))
        assertTrue(bothReply.contains("son las 10:55."))

        // 1:05 AM uses singular Spanish ("Es la 1:05.")
        val oneAm = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 1, 1, 5, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals("Es la 1:05.", OfflinePhoneActionPolicy.matchLocalInfoReply("¿Qué hora es?", oneAm, tz))

        // Relative, event, or settings questions must pass through to the LLM / command matcher.
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("¿Qué día es mañana?", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("¿A qué hora es el vuelo?", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("Dime la hora del vuelo", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("Cambia la fecha y hora del teléfono", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("Noticias del día de hoy", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("¿Qué día es el concierto?", millis, tz))
        assertNull(OfflinePhoneActionPolicy.matchLocalInfoReply("Pon una alarma a las 7", millis, tz))
    }

    @Test
    fun `matches natural Spanish open-app, song-change, and song-search commands offline`() {
        val politeOpen = OfflinePhoneActionPolicy.matchDirectCommand("Oye, ¿me puedes abrir Spotify por favor?")
        assertEquals(
            PhoneCommand.OpenApp("local-offline", null, "spotify"),
            politeOpen?.command,
        )

        val accentedOpen = OfflinePhoneActionPolicy.matchDirectCommand("Ábreme la cámara")
        assertEquals(
            PhoneCommand.OpenApp("local-offline", null, "camara"),
            accentedOpen?.command,
        )

        val enterApp = OfflinePhoneActionPolicy.matchDirectCommand("entra a YouTube")
        assertEquals(
            PhoneCommand.OpenApp("local-offline", null, "youtube"),
            enterApp?.command,
        )

        // Vague "abre esta aplicación" asks for the app name instead of failing or claiming offline.
        assertNull(OfflinePhoneActionPolicy.matchDirectCommand("abre esta aplicación"))
        val vagueReply = OfflinePhoneActionPolicy.matchLocalInfoReply("abre esta aplicación")
        assertNotNull(vagueReply)
        assertTrue(vagueReply!!.contains("Qué aplicación"))

        // Natural Spanish media transport commands.
        for (phrase in listOf("cambia la canción", "cámbiame la canción", "pasa la canción", "pon la siguiente")) {
            val match = OfflinePhoneActionPolicy.matchDirectCommand(phrase)
            assertEquals(
                phrase,
                PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA, "next"),
                match?.command,
            )
        }
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA, "pause"),
            OfflinePhoneActionPolicy.matchDirectCommand("pon pausa")?.command,
        )
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA, "play"),
            OfflinePhoneActionPolicy.matchDirectCommand("pon la música")?.command,
        )

        // Song/artist search commands.
        val songSearch = OfflinePhoneActionPolicy.matchDirectCommand("busca la canción Bohemian Rhapsody")
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA_SEARCH, "bohemian rhapsody"),
            songSearch?.command,
        )

        val spotifySearch = OfflinePhoneActionPolicy.matchDirectCommand("pon Soda Stereo en Spotify")
        assertEquals(
            PhoneCommand.SystemControl(
                "local-offline",
                null,
                SystemAction.MEDIA_SEARCH,
                "soda stereo",
                label = "spotify",
            ),
            spotifySearch?.command,
        )

        val llmSearch = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "ACCION: buscar_musica Coldplay\nRESPUESTA: Buscando Coldplay en el reproductor.",
        )
        assertEquals(
            PhoneCommand.SystemControl("local-offline", null, SystemAction.MEDIA_SEARCH, "Coldplay"),
            llmSearch.action?.command,
        )

        // Torch informational question should NOT toggle the flashlight.
        assertNull(OfflinePhoneActionPolicy.matchDirectCommand("¿La linterna funciona bien?"))
    }

    @Test
    fun `preserves multi-line poems after RESPUESTA and routes creative chat away from device action mode`() {
        val inlinePoem = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "ACCION: ninguna\nRESPUESTA: Bajo la lluvia serena,\ncanta el viento en el jardín,\ny la noche se serena.",
        )
        assertNull(inlinePoem.action)
        assertEquals(
            "Bajo la lluvia serena,\ncanta el viento en el jardín,\ny la noche se serena.",
            inlinePoem.reply,
        )

        val bareHeaderPoem = OfflinePhoneActionPolicy.parseModelActionAndReply(
            "RESPUESTA:\nLuz de luna en el cristal,\nsilencio azul sobre el mar.",
        )
        assertNull(bareHeaderPoem.action)
        assertEquals(
            "Luz de luna en el cristal,\nsilencio azul sobre el mar.",
            bareHeaderPoem.reply,
        )

        assertFalse(OfflinePhoneActionPolicy.looksLikeDeviceAction("Dame un poema corto sobre la lluvia"))
        assertFalse(OfflinePhoneActionPolicy.looksLikeDeviceAction("Conversemos un rato sobre música"))
        assertTrue(OfflinePhoneActionPolicy.looksLikeDeviceAction("Sube el volumen de la música"))
        assertTrue(OfflinePhoneActionPolicy.looksLikeDeviceAction("Abre Spotify por favor"))
        assertTrue(OfflinePhoneActionPolicy.looksLikeDeviceAction("Limpia la caché del teléfono"))
    }
}
