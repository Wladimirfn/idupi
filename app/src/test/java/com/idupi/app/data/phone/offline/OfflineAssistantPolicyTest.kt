package com.idupi.app.data.phone.offline

import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineAssistantPolicyTest {

    private val tz: TimeZone = TimeZone.getTimeZone("America/Santiago")
    private val baseNowMillis: Long = Calendar.getInstance(tz).apply {
        set(2026, Calendar.DECEMBER, 1, 15, 20, 0) // Tuesday, Dec 1 2026, 15:20
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    @Test
    fun `matches voice recorder start, stop, and status commands`() {
        assertEquals(OfflineAssistantIntent.StartRecording, OfflineAssistantPolicy.match("Activa el grabador"))
        assertEquals(OfflineAssistantIntent.StartRecording, OfflineAssistantPolicy.match("Por favor empieza a grabar"))
        assertEquals(OfflineAssistantIntent.StartRecording, OfflineAssistantPolicy.match("Graba una nota de voz"))
        assertEquals(OfflineAssistantIntent.StopRecording, OfflineAssistantPolicy.match("Corta la grabación"))
        assertEquals(OfflineAssistantIntent.StopRecording, OfflineAssistantPolicy.match("Detén el grabador"))
        assertEquals(OfflineAssistantIntent.StopRecording, OfflineAssistantPolicy.match("Apaga el grabador"))
        assertEquals(OfflineAssistantIntent.RecordingStatus, OfflineAssistantPolicy.match("¿Estás grabando?"))
    }

    @Test
    fun `matches notepad save and list commands and formats stored items`() {
        val save1 = OfflineAssistantPolicy.match("Guarda en mi bloc de notas que debo cambiar aceite 5W-30")
        assertEquals(
            OfflineAssistantIntent.SaveNote("Debo cambiar aceite 5W-30"),
            save1,
        )
        val save2 = OfflineAssistantPolicy.match("Toma una nota: revisar presión de neumáticos")
        assertEquals(
            OfflineAssistantIntent.SaveNote("Revisar presión de neumáticos"),
            save2,
        )
        val save3 = OfflineAssistantPolicy.match("Guarda comprar pan en mi block de notas")
        assertEquals(
            OfflineAssistantIntent.SaveNote("Comprar pan"),
            save3,
        )
        assertEquals(OfflineAssistantIntent.ListNotes, OfflineAssistantPolicy.match("Muestra mis notas"))
        assertEquals(OfflineAssistantIntent.ListNotes, OfflineAssistantPolicy.match("¿Qué tengo en mi bloc de notas?"))
        assertEquals(OfflineAssistantIntent.ListReminders, OfflineAssistantPolicy.match("¿Qué recordatorios tengo?"))

        val formatted = OfflineAssistantPolicy.formatStoredItems(
            memories = listOf(
                PhoneMemoryEntry(
                    id = "m1",
                    topicKey = "note/aceite",
                    category = PhoneMemoryEntry.CATEGORY_NOTE,
                    content = "Cambiar aceite 5W-30",
                    updatedAtMillis = 2_000L,
                ),
            ),
            remindersOnly = false,
        )
        assertTrue(formatted.contains("Cambiar aceite 5W-30"))
    }

    @Test
    fun `matches maps, directions, and stopwatch commands and encodes safe geo URIs`() {
        assertEquals(
            OfflineAssistantIntent.OpenMaps(query = null, navigate = false),
            OfflineAssistantPolicy.match("Abre el mapa"),
        )
        assertEquals(
            OfflineAssistantIntent.OpenMaps(query = "costanera center", navigate = true),
            OfflineAssistantPolicy.match("Llévame a Costanera Center por favor"),
        )
        assertEquals(
            OfflineAssistantIntent.OpenMaps(query = "aeropuerto", navigate = true),
            OfflineAssistantPolicy.match("Dame indicaciones para ir al aeropuerto"),
        )
        assertEquals(
            OfflineAssistantIntent.OpenMaps(query = "farmacia", navigate = false),
            OfflineAssistantPolicy.match("Busca farmacia en el mapa"),
        )
        assertEquals("geo:0,0?q=Costanera%20Center", OfflineAssistantPolicy.buildGeoUri("Costanera Center"))
        assertEquals(OfflineAssistantIntent.OpenStopwatch, OfflineAssistantPolicy.match("Pon un cronómetro"))
    }

    @Test
    fun `matches relative and absolute wake-up alarms and relative reminder timers`() {
        // 15:20 + 30 min = 15:50
        val relWake = OfflineAssistantPolicy.match("Despiértame en 30 minutos", baseNowMillis, tz)
        assertEquals(OfflineAssistantIntent.SetAlarm(15, 50, "Despertador"), relWake)

        // 15:20 + 1h 30m = 16:50
        val relHourHalf = OfflineAssistantPolicy.match("Despiértame en 1 hora y media", baseNowMillis, tz)
        assertEquals(OfflineAssistantIntent.SetAlarm(16, 50, "Despertador"), relHourHalf)

        val absWake = OfflineAssistantPolicy.match("Despiértame a las 7:30", baseNowMillis, tz)
        assertEquals(OfflineAssistantIntent.SetAlarm(7, 30, "Despertador"), absWake)

        val absEvening = OfflineAssistantPolicy.match("Pon una alarma a las 8 de la noche", baseNowMillis, tz)
        assertEquals(OfflineAssistantIntent.SetAlarm(20, 0, null), absEvening)

        val relReminder = OfflineAssistantPolicy.match("Recuérdame sacar el pan en 20 minutos", baseNowMillis, tz)
        assertEquals(OfflineAssistantIntent.SetTimer(1_200, "Sacar el pan"), relReminder)
    }

    @Test
    fun `parses Spanish dated reminders and calendar events accurately`() {
        val tomorrow = OfflineAssistantPolicy.match(
            "Recuérdame ir al médico mañana a las 10:30",
            baseNowMillis,
            tz,
        ) as? OfflineAssistantIntent.ScheduleEvent
        assertNotNull(tomorrow)
        assertEquals("Ir al médico", tomorrow!!.title)
        assertTrue(tomorrow.isReminder)
        val cal = Calendar.getInstance(tz).apply { timeInMillis = tomorrow.startMillis }
        assertEquals(2026, cal.get(Calendar.YEAR))
        assertEquals(Calendar.DECEMBER, cal.get(Calendar.MONTH))
        assertEquals(2, cal.get(Calendar.DAY_OF_MONTH))
        assertEquals(10, cal.get(Calendar.HOUR_OF_DAY))
        assertEquals(30, cal.get(Calendar.MINUTE))

        val friday = OfflineAssistantPolicy.match(
            "Agenda reunión con Ana el viernes a las 3 de la tarde",
            baseNowMillis,
            tz,
        ) as? OfflineAssistantIntent.ScheduleEvent
        assertNotNull(friday)
        assertEquals("Reunión con Ana", friday!!.title)
        val friCal = Calendar.getInstance(tz).apply { timeInMillis = friday.startMillis }
        assertEquals(Calendar.FRIDAY, friCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(4, friCal.get(Calendar.DAY_OF_MONTH)) // Tue Dec 1 -> Fri Dec 4
        assertEquals(15, friCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, friCal.get(Calendar.MINUTE))
    }

    @Test
    fun `answers direct personal memory questions deterministically from saved phone memories`() {
        val intent = OfflineAssistantPolicy.match("¿Recuerdas qué auto tengo?")
            as? OfflineAssistantIntent.DirectMemoryRecall
        assertNotNull(intent)
        assertEquals("profile/car", intent!!.preferredTopicKey)

        val memories = listOf(
            PhoneMemoryEntry(
                id = "m1",
                topicKey = "profile/car",
                category = PhoneMemoryEntry.CATEGORY_FACT,
                content = "Mi auto es un Suzuki Celerio 2023",
                pinned = true,
            ),
        )
        val answer = OfflineAssistantPolicy.answerDirectMemoryRecall(intent, memories)
        assertNotNull(answer)
        assertTrue(answer!!.contains("Suzuki Celerio 2023"))

        // Returns null when no memory exists so the LLM can answer naturally.
        assertNull(OfflineAssistantPolicy.answerDirectMemoryRecall(intent, emptyList()))
    }

    @Test
    fun `handles de la manana, midnight, am-pm, month rollover, and avoids false positives`() {
        // "de la mañana" must NOT trigger tomorrow or leave "de la" in the title.
        val fridayMorning = OfflineAssistantPolicy.match(
            "Recuérdame ir al médico el viernes a las 9 de la mañana",
            baseNowMillis,
            tz,
        ) as? OfflineAssistantIntent.ScheduleEvent
        assertNotNull(fridayMorning)
        assertEquals("Ir al médico", fridayMorning!!.title)
        val friCal = Calendar.getInstance(tz).apply { timeInMillis = fridayMorning.startMillis }
        assertEquals(Calendar.FRIDAY, friCal.get(Calendar.DAY_OF_WEEK))
        assertEquals(4, friCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, friCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, friCal.get(Calendar.MINUTE))

        // Word-boundary protection in RELATIVE_DURATION: never match ordinary words starting with s/h/m.
        assertNull(OfflineAssistantPolicy.match("Recuérdame comprar leche en un supermercado", baseNowMillis, tz))
        assertNull(OfflineAssistantPolicy.match("Recuérdame hablar de un hermano", baseNowMillis, tz))
        assertNull(OfflineAssistantPolicy.match("Recuérdame ver eso en un momento", baseNowMillis, tz))

        // No hijacking of ordinary phrases for recorder, maps, or dateless programming requests.
        assertNull(OfflineAssistantPolicy.match("Dame consejos para una grabación corta"))
        assertNull(OfflineAssistantPolicy.match("Ir a dormir"))
        assertNull(OfflineAssistantPolicy.match("Programa una función en Python", baseNowMillis, tz))

        // 12 de la noche -> 00:00, and dotted a.m. / p.m. clock times.
        assertEquals(
            OfflineAssistantIntent.SetAlarm(0, 0, null),
            OfflineAssistantPolicy.match("Pon una alarma a las 12 de la noche", baseNowMillis, tz),
        )
        assertEquals(
            OfflineAssistantIntent.SetAlarm(15, 0, null),
            OfflineAssistantPolicy.match("Pon una alarma a las 3 p.m.", baseNowMillis, tz),
        )

        // Month rollover protection when today is Dec 31 and scheduling Feb 15.
        val dec31 = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 31, 14, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val febEvent = OfflineAssistantPolicy.match(
            "Agenda chequeo el 15 de febrero a las 10 a.m.",
            dec31,
            tz,
        ) as? OfflineAssistantIntent.ScheduleEvent
        assertNotNull(febEvent)
        val febCal = Calendar.getInstance(tz).apply { timeInMillis = febEvent!!.startMillis }
        assertEquals(2027, febCal.get(Calendar.YEAR))
        assertEquals(Calendar.FEBRUARY, febCal.get(Calendar.MONTH))
        assertEquals(15, febCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(10, febCal.get(Calendar.HOUR_OF_DAY))

        // Accented note verbs + trailing punctuation.
        assertEquals(
            OfflineAssistantIntent.SaveNote("Revisar frenos"),
            OfflineAssistantPolicy.match("Guárdalo en mi bloc de notas: revisar frenos."),
        )
    }
}
