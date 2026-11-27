package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pending/expiry/consume rules for the suggested reply after "Abrir" (T5). */
class SuggestionOfferPolicyTest {

    private val now = 1_000_000L

    private fun offer(createdAt: Long = now): SuggestionOffer =
        SuggestionOffer("Sí, se puede bajar", "com.instagram.android", createdAt)

    private fun decide(
        offer: SuggestionOffer = offer(),
        nowMillis: Long = now + 900,
        targetForeground: Boolean = true,
        bubbleVisible: Boolean = true,
        bubbleExpanded: Boolean = false,
        bubbleEnabled: Boolean = true,
        phoneControlEnabled: Boolean = true,
        keyguardLocked: Boolean = false,
        accessibilityConnected: Boolean = true,
    ): SuggestionDecision = SuggestionOfferPolicy.decide(
        offer = offer,
        nowMillis = nowMillis,
        targetForeground = targetForeground,
        bubbleVisible = bubbleVisible,
        bubbleExpanded = bubbleExpanded,
        bubbleEnabled = bubbleEnabled,
        phoneControlEnabled = phoneControlEnabled,
        keyguardLocked = keyguardLocked,
        accessibilityConnected = accessibilityConnected,
    )

    @Test
    fun `the pending offer keeps the package and a trimmed reply`() {
        val created = SuggestionOfferPolicy.create("  Sí, se puede  ", " com.instagram.android ", now)

        assertEquals("Sí, se puede", created?.text)
        assertEquals("com.instagram.android", created?.packageName)
        assertEquals(now, created?.createdAtMillis)
    }

    @Test
    fun `a blank suggestion is never stored`() {
        assertNull(SuggestionOfferPolicy.create("   ", "com.whatsapp", now))
    }

    @Test
    fun `a pending offer expires after sixty seconds`() {
        val pending = offer()

        assertFalse(SuggestionOfferPolicy.expired(pending, now + 59_999))
        assertTrue(SuggestionOfferPolicy.expired(pending, now + 60_000))
    }

    @Test
    fun `it waits for the opened app or the ready delay`() {
        assertEquals(
            SuggestionDecision.Wait,
            decide(nowMillis = now + 100, targetForeground = false),
        )
        assertEquals(
            SuggestionDecision.Show,
            decide(nowMillis = now + 100, targetForeground = true),
        )
        assertEquals(
            SuggestionDecision.Show,
            decide(nowMillis = now + 800, targetForeground = false),
        )
    }

    @Test
    fun `an open panel waits and the chip shows after it collapses`() {
        assertEquals(
            SuggestionDecision.Wait,
            decide(bubbleExpanded = true),
        )
        assertEquals(
            SuggestionDecision.Show,
            decide(bubbleExpanded = false),
        )
    }

    @Test
    fun `a hidden bubble asks for a temporary session only with the setting off`() {
        // The owner's setting on: the normal gate brings the bubble up.
        assertEquals(
            SuggestionDecision.Wait,
            decide(bubbleVisible = false, bubbleEnabled = true),
        )
        // Setting off, phone control on, app ready: the suggestion-only show.
        assertEquals(
            SuggestionDecision.RequestTemporarySession,
            decide(bubbleVisible = false, bubbleEnabled = false),
        )
        // Setting off but still inside the ready delay: wait, do not flash.
        assertEquals(
            SuggestionDecision.Wait,
            decide(
                nowMillis = now + 100,
                targetForeground = false,
                bubbleVisible = false,
                bubbleEnabled = false,
            ),
        )
    }

    @Test
    fun `expiry wins over every other gate`() {
        assertEquals(
            SuggestionDecision.Drop(SuggestionDropReason.EXPIRED),
            decide(
                nowMillis = now + 60_000,
                keyguardLocked = true,
                phoneControlEnabled = false,
                accessibilityConnected = false,
            ),
        )
    }

    @Test
    fun `keyguard accessibility and phone control drop the offer`() {
        assertEquals(
            SuggestionDecision.Drop(SuggestionDropReason.KEYGUARD),
            decide(keyguardLocked = true),
        )
        assertEquals(
            SuggestionDecision.Drop(SuggestionDropReason.ACCESSIBILITY_OFF),
            decide(accessibilityConnected = false),
        )
        assertEquals(
            SuggestionDecision.Drop(SuggestionDropReason.PHONE_CONTROL_OFF),
            decide(phoneControlEnabled = false),
        )
    }
}
