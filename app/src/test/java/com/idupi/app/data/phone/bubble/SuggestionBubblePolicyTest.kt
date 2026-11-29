package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules for the suggested-reply bubble after "Abrir" (alert actions T5). */
class SuggestionBubblePolicyTest {

    @Test
    fun `the bubble state machine follows arm chip badge card consumed`() {
        var state = SuggestionBubbleState.IDLE

        state = SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.ARM)
        assertEquals(SuggestionBubbleState.ARMED, state)

        state = SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.CHIP_SHOWN)
        assertEquals(SuggestionBubbleState.CHIP, state)
        assertTrue(SuggestionBubbleStateMachine.chipVisible(state))
        assertFalse(SuggestionBubbleStateMachine.dotVisible(state))

        state = SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.CHIP_TIMEOUT)
        assertEquals(SuggestionBubbleState.BADGE, state)
        assertTrue(SuggestionBubbleStateMachine.dotVisible(state))
        assertFalse(SuggestionBubbleStateMachine.chipVisible(state))

        state = SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.TAP_BUBBLE)
        assertEquals(SuggestionBubbleState.CARD, state)
        assertTrue(SuggestionBubbleStateMachine.cardVisible(state))
        assertTrue(SuggestionBubbleStateMachine.dotVisible(state))

        state = SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.CONSUME)
        assertEquals(SuggestionBubbleState.CONSUMED, state)
        assertFalse(SuggestionBubbleStateMachine.dotVisible(state))
        assertFalse(SuggestionBubbleStateMachine.cardVisible(state))
    }

    @Test
    fun `dismiss clears the chip and the badge from every armed state`() {
        listOf(
            SuggestionBubbleState.ARMED,
            SuggestionBubbleState.CHIP,
            SuggestionBubbleState.BADGE,
            SuggestionBubbleState.CARD,
        ).forEach { state ->
            assertEquals(
                SuggestionBubbleState.CONSUMED,
                SuggestionBubbleStateMachine.reduce(state, SuggestionBubbleEvent.DISMISS),
            )
        }
    }

    @Test
    fun `a normal tap without the badge leaves the flow unchanged`() {
        assertEquals(
            SuggestionBubbleState.CHIP,
            SuggestionBubbleStateMachine.reduce(
                SuggestionBubbleState.CHIP,
                SuggestionBubbleEvent.TAP_BUBBLE,
            ),
        )
        assertEquals(
            SuggestionBubbleState.ARMED,
            SuggestionBubbleStateMachine.reduce(
                SuggestionBubbleState.ARMED,
                SuggestionBubbleEvent.TAP_BUBBLE,
            ),
        )
    }

    @Test
    fun `a new suggestion re-arms a consumed flow`() {
        assertEquals(
            SuggestionBubbleState.ARMED,
            SuggestionBubbleStateMachine.reduce(
                SuggestionBubbleState.CONSUMED,
                SuggestionBubbleEvent.ARM,
            ),
        )
    }

    @Test
    fun `only a message with a non-blank reply is eligible`() {
        assertTrue(
            SuggestionEligibility.eligible(
                "Sí, se puede bajar",
                promotion = false,
                isMail = false,
            )
        )
        assertFalse(SuggestionEligibility.eligible("   ", promotion = false, isMail = false))
        assertFalse(SuggestionEligibility.eligible("Oferta", promotion = true, isMail = false))
        assertFalse(
            SuggestionEligibility.eligible(
                "Gracias, quedo atento",
                promotion = false,
                isMail = true,
            )
        )
    }

    @Test
    fun `the chip is capped at seventy percent and four lines`() {
        val layout = SuggestionChipPolicy.layout(1_000)

        assertEquals(700, layout.maxWidthPx)
        assertEquals(4, layout.maxLines)
        assertTrue(layout.ellipsize)
        assertFalse(SuggestionChipPolicy.shouldEllipsize(4))
        assertTrue(SuggestionChipPolicy.shouldEllipsize(5))
    }
}
