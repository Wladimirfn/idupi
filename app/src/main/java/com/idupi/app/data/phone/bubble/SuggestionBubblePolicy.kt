package com.idupi.app.data.phone.bubble

/**
 * Suggested-reply-after-"Abrir" rules (alert actions T5).
 *
 * The whole flow is pure here: eligibility, the bubble state machine and the
 * chip's size/ellipsis decision. The overlay only renders it and calls the
 * accessibility service for "Pegar".
 */

enum class SuggestionBubbleState { IDLE, ARMED, CHIP, BADGE, CARD, CONSUMED }

enum class SuggestionBubbleEvent { ARM, CHIP_SHOWN, CHIP_TIMEOUT, TAP_BUBBLE, CONSUME, DISMISS }

object SuggestionBubbleStateMachine {

    /**
     * ARMED (wiggle) -> CHIP (chip for a few seconds) -> BADGE (red dot) ->
     * CARD (tap) -> CONSUMED (copy/paste/close/outside). A new [ARM] always
     * restarts the flow, even after it was consumed.
     */
    fun reduce(state: SuggestionBubbleState, event: SuggestionBubbleEvent): SuggestionBubbleState =
        when (event) {
            SuggestionBubbleEvent.ARM -> SuggestionBubbleState.ARMED
            SuggestionBubbleEvent.CHIP_SHOWN ->
                if (state == SuggestionBubbleState.ARMED) SuggestionBubbleState.CHIP else state
            SuggestionBubbleEvent.CHIP_TIMEOUT ->
                if (state == SuggestionBubbleState.CHIP) SuggestionBubbleState.BADGE else state
            SuggestionBubbleEvent.TAP_BUBBLE ->
                if (state == SuggestionBubbleState.BADGE) SuggestionBubbleState.CARD else state
            SuggestionBubbleEvent.CONSUME,
            SuggestionBubbleEvent.DISMISS,
            -> if (state == SuggestionBubbleState.IDLE) state else SuggestionBubbleState.CONSUMED
        }

    fun dotVisible(state: SuggestionBubbleState): Boolean =
        state == SuggestionBubbleState.BADGE || state == SuggestionBubbleState.CARD

    fun chipVisible(state: SuggestionBubbleState): Boolean =
        state == SuggestionBubbleState.CHIP

    fun cardVisible(state: SuggestionBubbleState): Boolean =
        state == SuggestionBubbleState.CARD
}

/**
 * A message with a ready reply is the only thing that arms the bubble. Mail
 * alerts are conversations too, but the owner writes mail in a different flow;
 * promotions never get a suggestion.
 */
object SuggestionEligibility {

    fun eligible(suggestedReply: String, promotion: Boolean, isMail: Boolean): Boolean =
        !promotion && !isMail && suggestedReply.isNotBlank()
}

/** Chip geometry: wraps, max 70% of the screen, max 4 lines with an ellipsis. */
data class SuggestionChipLayout(
    val maxWidthPx: Int,
    val maxLines: Int,
    val ellipsize: Boolean,
)

object SuggestionChipPolicy {

    const val MAX_SCREEN_FRACTION = 0.7f
    const val MAX_LINES = 4

    fun layout(screenWidthPx: Int): SuggestionChipLayout = SuggestionChipLayout(
        maxWidthPx = (screenWidthPx * MAX_SCREEN_FRACTION).toInt().coerceAtLeast(1),
        maxLines = MAX_LINES,
        ellipsize = true,
    )

    /** Whether a text that needs [lineCount] lines is truncated at [MAX_LINES]. */
    fun shouldEllipsize(lineCount: Int): Boolean = lineCount > MAX_LINES
}
