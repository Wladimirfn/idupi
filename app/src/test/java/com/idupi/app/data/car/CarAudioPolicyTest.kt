package com.idupi.app.data.car

import com.idupi.app.data.inbox.inboxConversationKey
import com.idupi.app.data.phone.memory.PhoneMemoryEntry
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CarAudioPolicyTest {

    @Test
    fun `root tabs are strictly browsable and leaf tab items are playable with clean singular-plural copy`() {
        val rootTabs = CarAudioPolicy.buildRootTabs(
            openAlertsCount = 3,
            isRecording = true,
            recordingsCount = 2,
        )
        assertEquals(3, rootTabs.size)
        assertTrue("Every Android Auto root tab must be FLAG_BROWSABLE", rootTabs.all { it.browsable })
        assertEquals("3 alertas prioritarias", rootTabs[0].subtitle)
        assertEquals("Grabando audio ahora", rootTabs[1].subtitle)
        assertTrue("Asistente tab should render as a cockpit grid", rootTabs[1].preferGrid)
        assertEquals("2 grabaciones", rootTabs[2].subtitle)

        val assistantItems = CarAudioPolicy.buildAssistantTabItems(
            lastAnswer = "Tu auto es un Suzuki Celerio 2023",
            isRecording = false,
            notesCount = 1,
            remindersCount = 1,
        )
        assertTrue(assistantItems.all { !it.browsable })
        assertTrue(assistantItems.any { it.id == CarAudioPolicy.ITEM_LISTEN_DIRECT })
        assertTrue(assistantItems.any { it.id == CarAudioPolicy.ITEM_ASK_ASSISTANT_CARD })
        assertTrue(assistantItems.any { it.id == CarAudioPolicy.ITEM_TOGGLE_RECORDER && it.title == "Grabar nota de voz" })
        val notesNode = assistantItems.first { it.id == CarAudioPolicy.ITEM_READ_NOTES_REMINDERS }
        assertEquals("1 recordatorio · 1 nota guardada", notesNode.subtitle)

        val emptyRecs = CarAudioPolicy.buildRecordingsTabItems(emptyList())
        assertEquals(1, emptyRecs.size)
        assertFalse(emptyRecs.first().browsable)
        assertEquals(CarAudioPolicy.ITEM_EMPTY_RECORDINGS, emptyRecs.first().id)
    }

    @Test
    fun `prioritizes open non-promotional non-silenced alerts by importance and builds driving-safe scripts`() {
        val alerts = listOf(
            InboxItem(
                id = "low1",
                app = "whatsapp",
                sender = "Grupo",
                conversation = "Grupo",
                text = "Ok gracias",
                importance = InboxImportance.LOW,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-01T10:00:00Z",
            ),
            InboxItem(
                id = "silenced1",
                app = "whatsapp",
                sender = "Chat Silenciado",
                conversation = "Chat Silenciado",
                text = "Spam de grupo",
                importance = InboxImportance.HIGH,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-01T11:30:00Z",
            ),
            InboxItem(
                id = "promo1",
                app = "gmail",
                sender = "Oferta",
                conversation = "Oferta",
                text = "50% OFF",
                importance = InboxImportance.HIGH,
                promotion = true,
                state = InboxItemState.OPEN,
            ),
            InboxItem(
                id = "superseded1",
                app = "whatsapp",
                sender = "Ana",
                conversation = "Ana",
                text = "Viejo",
                importance = InboxImportance.HIGH,
                supersededBy = "high1",
                state = InboxItemState.OPEN,
            ),
            InboxItem(
                id = "high1",
                app = "whatsapp",
                appLabel = "WhatsApp",
                sender = "Ana",
                conversation = "Ana",
                summary = "Pregunta si pasas a buscar las llaves en https://maps.example.com/abc",
                suggestedReply = "Voy saliendo ahora",
                importance = InboxImportance.HIGH,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-01T11:00:00Z",
            ),
            InboxItem(
                id = "closed1",
                app = "whatsapp",
                sender = "Pedro",
                conversation = "Pedro",
                text = "Ya listo",
                importance = InboxImportance.HIGH,
                state = InboxItemState.DISMISSED,
            ),
        )
        val silenced = setOf(inboxConversationKey("whatsapp", "Chat Silenciado"))

        val prioritized = CarAudioPolicy.prioritizeOpenAlerts(alerts, silenced)
        assertEquals(listOf("high1", "low1"), prioritized.map { it.id })

        val alertNodes = CarAudioPolicy.buildAlertsTabItems(alerts, silenced)
        assertTrue(alertNodes.all { !it.browsable })
        assertEquals(CarAudioPolicy.ITEM_PLAY_ALERTS_BRIEFING, alertNodes[0].id)
        assertEquals("Ana · WhatsApp", alertNodes[1].title)

        val briefing = CarAudioPolicy.buildAlertsBriefingScript(alerts, silenced, maxItems = 1)
        assertTrue(briefing.contains("Tienes 2 alertas abiertas"))
        assertTrue(briefing.contains("Ana por WhatsApp"))
        assertTrue(briefing.contains("un enlace"))
        assertTrue(briefing.contains("Y una alerta más en tu bandeja"))
        assertFalse(briefing.contains("https://"))
        assertFalse(briefing.contains("Chat Silenciado"))

        val single = CarAudioPolicy.buildAlertReadoutScript(prioritized.first())
        assertTrue(single.contains("Respuesta sugerida: Voy saliendo ahora"))
    }

    @Test
    fun `cleans markdown and links for smooth TTS and formats notes, reminders, and 1-am status`() {
        val cleaned = CarAudioPolicy.cleanForCarTts("**Hola** revisa [el mapa](https://example.com) y `código`\n• Punto uno")
        assertEquals("Hola revisa el mapa y código. Punto uno", cleaned)

        val memories = listOf(
            PhoneMemoryEntry(
                id = "r1",
                topicKey = "reminder/bencina",
                category = PhoneMemoryEntry.CATEGORY_NOTE,
                content = "Recordatorio: Cargar bencina",
                updatedAtMillis = 2_000L,
            ),
            PhoneMemoryEntry(
                id = "n1",
                topicKey = "note/aceite",
                category = PhoneMemoryEntry.CATEGORY_NOTE,
                content = "Cambiar aceite 5W-30",
                updatedAtMillis = 1_000L,
            ),
        )
        assertEquals(1, CarAudioPolicy.countReminders(memories))
        assertEquals(1, CarAudioPolicy.countNotes(memories))
        val script = CarAudioPolicy.buildNotesAndRemindersScript(memories)
        assertTrue(script.contains("Recordatorios:"))
        assertTrue(script.contains("Cargar bencina"))
        assertTrue(script.contains("Notas:"))
        assertTrue(script.contains("Cambiar aceite 5W-30"))

        val oneAmStatus = CarAudioPolicy.buildStatusBriefingScript(
            timeText = "01:15",
            dateText = "martes 1 de diciembre",
            batteryPct = 82,
            isCharging = true,
            openAlertsCount = 1,
            modelLabel = "Pro · Qwen 3 4B",
            isRecording = true,
        )
        assertTrue(oneAmStatus.contains("Es la 01:15"))
        assertTrue(oneAmStatus.contains("82 por ciento, cargando"))
        assertTrue(oneAmStatus.contains("una alerta abierta"))
        assertTrue(oneAmStatus.contains("Pro · Qwen 3 4B"))
        assertTrue(oneAmStatus.contains("grabador de voz está activo"))
    }

    @Test
    fun `trusts system Android Auto and Google Assistant while blocking sideloaded package squatters`() {
        assertTrue(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "com.google.android.projection.gearhead",
                clientUid = 10200,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = true,
            ),
        )
        assertTrue(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "com.google.android.googlequicksearchbox",
                clientUid = 10201,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = true,
            ),
        )
        assertTrue(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "android",
                clientUid = 1000,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = true,
            ),
        )
        assertTrue(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "com.idupi.app",
                clientUid = 10500,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = false,
            ),
        )
        // Sideloaded app squatting an allowlisted package name must be rejected!
        assertFalse(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "com.android.car.media",
                clientUid = 10998,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = false,
            ),
        )
        assertFalse(
            CarAudioPolicy.isTrustedMediaBrowserClient(
                packageName = "com.evil.snooper",
                clientUid = 10999,
                ownUid = 10500,
                isSystemOrUpdatedSystemApp = true,
            ),
        )
    }
}
