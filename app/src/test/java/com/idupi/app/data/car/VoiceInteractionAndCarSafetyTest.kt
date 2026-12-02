package com.idupi.app.data.car

import com.idupi.app.data.phone.voice.VoiceInteractionRoute
import com.idupi.app.data.phone.voice.VoiceInteractionRoutePolicy
import com.idupi.app.domain.model.InboxImportance
import com.idupi.app.domain.model.InboxItem
import com.idupi.app.domain.model.InboxItemState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies Block 1 driving safety and One UI 9.0 native voice routing invariants:
 * - Driving noise filter blocks browser news, social suggestions, live-location banners, and promos
 * - Alerts are grouped by conversation and normalized for natural Spanish TTS
 * - Burst throttle prevents repeated dashboard audio pings (8-pings-in-7s regression)
 * - Steering-wheel double-tap detector triggers hands-free listening cleanly
 * - VoiceInteractionSession routes car presses to hands-free listening even while locked
 */
class VoiceInteractionAndCarSafetyTest {

    @Test
    fun `driving noise filter drops news, reddit, live location, and promos while keeping real emails and chats`() {
        val items = listOf(
            InboxItem(
                id = "wa-loc",
                app = "com.whatsapp",
                appLabel = "WhatsApp",
                conversation = "Ubicación en tiempo real de WhatsApp",
                sender = "WhatsApp",
                text = "Compartiendo ubicación en tiempo real",
                importance = InboxImportance.LOW,
                state = InboxItemState.OPEN,
            ),
            InboxItem(
                id = "edge-news",
                app = "com.microsoft.emmx",
                appLabel = "Edge",
                conversation = "Titular de noticias",
                sender = "Edge",
                text = "Activistas exigen nuevas medidas",
                importance = InboxImportance.LOW,
                state = InboxItemState.OPEN,
            ),
            InboxItem(
                id = "reddit-post",
                app = "com.reddit.frontpage",
                appLabel = "Reddit",
                conversation = "dodirepack",
                sender = "Reddit",
                text = "Gta 6 on Dodi repack ???",
                importance = InboxImportance.LOW,
                state = InboxItemState.OPEN,
            ),
            InboxItem(
                id = "outlook-1",
                app = "com.microsoft.office.outlook",
                appLabel = "Outlook",
                conversation = "Manuel Melian Hernandez",
                sender = "Manuel Melian Hernandez",
                text = "Reporte diario Supervisores 02-12-2026",
                importance = InboxImportance.MEDIUM,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-02T19:31:00Z",
            ),
            InboxItem(
                id = "outlook-2",
                app = "com.microsoft.office.outlook",
                appLabel = "Outlook",
                conversation = "Manuel Melian Hernandez",
                sender = "Manuel Melian Hernandez",
                text = "Actividades SADEMA 02-12-2026",
                importance = InboxImportance.MEDIUM,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-02T19:33:00Z",
            ),
            InboxItem(
                id = "mp-pay",
                app = "com.mercadopago.wallet",
                appLabel = "Mercado Pago",
                conversation = "Pagaste a 40665-sbx munita",
                sender = "Mercado Pago",
                text = "Debitamos $ 23.848 de tu cuenta.",
                importance = InboxImportance.MEDIUM,
                state = InboxItemState.OPEN,
                receivedAt = "2026-12-02T17:30:00Z",
            ),
        )

        val partition = CarAudioPolicy.partitionDrivingAlerts(items)
        assertEquals(3, partition.filteredNoiseCount)
        assertEquals(3, partition.relevantItems.size)
        assertEquals(2, partition.groups.size)
        assertEquals(2, partition.groups.first().count)

        val script = CarAudioPolicy.buildGroupedBriefingFallback(partition)
        assertTrue("grouped sender count should appear", script.contains("(2 mensajes)"))
        assertTrue("date must normalize for Spanish TTS", script.contains("2 de diciembre"))
        assertTrue("currency must normalize for Spanish TTS", script.contains("23.848 pesos"))
        assertFalse("opaque merchant code should be stripped", script.contains("40665-sbx"))
        assertTrue("filtered noise count should be acknowledged", script.contains("Filtré 3 avisos de ruido"))
        assertFalse(script.contains("Edge"))
        assertFalse(script.contains("Reddit"))
        assertFalse(script.contains("tiempo real"))
    }

    @Test
    fun `car alert throttle suppresses rapid 8-in-7s bursts while allowing spaced pings`() {
        val throttle = CarAlertThrottle(
            conversationCooldownMs = 15_000L,
            globalBurstCooldownMs = 5_000L,
        )
        assertTrue(throttle.shouldAudiblyAlert("wa|grupo", 1_000L))
        // Rapid burst within 7 seconds must update silently.
        assertFalse(throttle.shouldAudiblyAlert("wa|grupo", 2_000L))
        assertFalse(throttle.shouldAudiblyAlert("wa|otro", 3_000L))
        assertFalse(throttle.shouldAudiblyAlert("wa|grupo", 8_000L))
        // Different conversation after global 5s cooldown can ping.
        assertTrue(throttle.shouldAudiblyAlert("wa|otro", 6_500L))
        // Original conversation allowed again after 15s conversation cooldown AND 5s global cooldown.
        assertTrue(throttle.shouldAudiblyAlert("wa|grupo", 16_500L))
    }

    @Test
    fun `steering-wheel double-tap detector triggers only on rapid matching key pair`() {
        val detector = SteeringDoubleTapDetector(windowMs = 850L)
        assertFalse(detector.onKeyPress(87, 1_000L))
        assertTrue(detector.onKeyPress(87, 1_500L))
        // State resets after trigger so a third immediate press does not double-fire.
        assertFalse(detector.onKeyPress(87, 1_800L))
        // Different key does not pair with previous key.
        assertFalse(detector.onKeyPress(85, 2_000L))
        // Too slow (> 850 ms) does not trigger.
        assertFalse(detector.onKeyPress(85, 3_500L))
    }

    @Test
    fun `voice interaction route policy prioritizes hands-free car mode even on lockscreen`() {
        assertEquals(
            VoiceInteractionRoute.CAR_HANDS_FREE_LISTEN,
            VoiceInteractionRoutePolicy.decide(
                isCarConnected = true,
                isKeyguardLocked = true,
                isBubbleAttached = false,
                hasMicrophonePermission = true,
            ),
        )
        assertEquals(
            VoiceInteractionRoute.BUBBLE_DICTATION,
            VoiceInteractionRoutePolicy.decide(
                isCarConnected = false,
                isKeyguardLocked = false,
                isBubbleAttached = true,
                hasMicrophonePermission = true,
            ),
        )
        assertEquals(
            VoiceInteractionRoute.ASSIST_ENTRY_FALLBACK,
            VoiceInteractionRoutePolicy.decide(
                isCarConnected = false,
                isKeyguardLocked = true,
                isBubbleAttached = true,
                hasMicrophonePermission = true,
            ),
        )
    }
}
