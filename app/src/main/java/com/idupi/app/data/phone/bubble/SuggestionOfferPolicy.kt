package com.idupi.app.data.phone.bubble

/**
 * One suggested reply waiting for the bubble to be able to show it
 * (alert actions T5 follow-up).
 *
 * "Abrir" runs while IDUPI's own activity is still in front, so the first
 * offer usually cannot be drawn yet. The host keeps the offer pending until
 * the target app is in the foreground or the ready delay passes, and the
 * bubble consumes it when it is visible and collapsed.
 */
data class SuggestionOffer(
    val text: String,
    val packageName: String,
    val createdAtMillis: Long,
    /** Conversation the suggestion came from (empty when unknown). */
    val app: String = "",
    val conversation: String = "",
)

/** Why a pending suggestion is dropped before the chip was shown. */
enum class SuggestionDropReason(val logValue: String) {
    EXPIRED("expired"),
    KEYGUARD("keyguard"),
    ACCESSIBILITY_OFF("accessibility off"),
    PHONE_CONTROL_OFF("phone control off"),
    SESSION_ENDED("session ended"),
    DESTROYED("overlay destroyed"),
}

/** What to do with one pending offer right now. */
sealed class SuggestionDecision {
    object Wait : SuggestionDecision()
    object Show : SuggestionDecision()
    object RequestTemporarySession : SuggestionDecision()
    data class Drop(val reason: SuggestionDropReason) : SuggestionDecision()
}

/**
 * Pending store, expiry and delivery rules for T5.
 *
 * The pending offer lives for [EXPIRY_MILLIS] so the bubble can wait for the
 * opened chat without blocking the "Abrir" tap. The delivery gate is pure so
 * the precedence (expiry, accessibility, keyguard, phone control, panel state,
 * temporary session) is pinned by JVM tests instead of by eye on a phone.
 */
object SuggestionOfferPolicy {

    /** A pending suggestion that nobody consumed in this window is stale. */
    const val EXPIRY_MILLIS = 60_000L

    /** Time the opened app usually needs to reach the foreground. */
    const val READY_DELAY_MILLIS = 800L

    /** Retry cadence while the bubble/panel is not ready yet. */
    const val RETRY_MILLIS = 500L

    /** Fast retry window; after it, visibility/mode changes wake the flow. */
    const val RETRY_WINDOW_MILLIS = 10_000L

    /** How long a bubble shown only for this suggestion may stay up. */
    const val TEMPORARY_SESSION_MILLIS = 120_000L

    fun create(
        text: String,
        packageName: String,
        nowMillis: Long,
        app: String = "",
        conversation: String = "",
    ): SuggestionOffer? {
        val suggestion = text.trim()
        if (suggestion.isEmpty()) return null
        return SuggestionOffer(
            text = suggestion,
            packageName = packageName.trim(),
            createdAtMillis = nowMillis,
            app = app.trim(),
            conversation = conversation.trim(),
        )
    }

    fun expired(offer: SuggestionOffer, nowMillis: Long): Boolean =
        nowMillis - offer.createdAtMillis >= EXPIRY_MILLIS

    fun ready(offer: SuggestionOffer, nowMillis: Long): Boolean =
        nowMillis - offer.createdAtMillis >= READY_DELAY_MILLIS

    /**
     * Decides one pending offer. [bubbleVisible] means the window is attached;
     * [bubbleExpanded] means the owner has the panel open. The temporary
     * session is only requested with the owner's bubble setting off, phone
     * control on and the phone unlocked.
     */
    fun decide(
        offer: SuggestionOffer,
        nowMillis: Long,
        targetForeground: Boolean,
        bubbleVisible: Boolean,
        bubbleExpanded: Boolean,
        bubbleEnabled: Boolean,
        phoneControlEnabled: Boolean,
        keyguardLocked: Boolean,
        accessibilityConnected: Boolean,
    ): SuggestionDecision {
        if (expired(offer, nowMillis)) return SuggestionDecision.Drop(SuggestionDropReason.EXPIRED)
        val ready = targetForeground || ready(offer, nowMillis)
        return gate(
            ready = ready,
            bubbleVisible = bubbleVisible,
            bubbleExpanded = bubbleExpanded,
            bubbleEnabled = bubbleEnabled,
            phoneControlEnabled = phoneControlEnabled,
            keyguardLocked = keyguardLocked,
            accessibilityConnected = accessibilityConnected,
        )
    }

    /**
     * Shared gate for both the F1 suggestion and the Navi rows: no overlay
     * above the keyguard, phone control and accessibility are required, a
     * hidden bubble with the owner's setting off gets a temporary session, and
     * an expanded panel waits for its collapse.
     */
    fun gate(
        ready: Boolean,
        bubbleVisible: Boolean,
        bubbleExpanded: Boolean,
        bubbleEnabled: Boolean,
        phoneControlEnabled: Boolean,
        keyguardLocked: Boolean,
        accessibilityConnected: Boolean,
    ): SuggestionDecision {
        if (!accessibilityConnected) {
            return SuggestionDecision.Drop(SuggestionDropReason.ACCESSIBILITY_OFF)
        }
        if (keyguardLocked) return SuggestionDecision.Drop(SuggestionDropReason.KEYGUARD)
        if (!phoneControlEnabled) {
            return SuggestionDecision.Drop(SuggestionDropReason.PHONE_CONTROL_OFF)
        }
        if (bubbleVisible) {
            if (bubbleExpanded) return SuggestionDecision.Wait
            return if (ready) SuggestionDecision.Show else SuggestionDecision.Wait
        }
        // The owner's setting normally brings the bubble up; a suggestion-only
        // session may override it once the app is in front or the delay passed.
        if (bubbleEnabled) return SuggestionDecision.Wait
        return if (ready) SuggestionDecision.RequestTemporarySession else SuggestionDecision.Wait
    }
}
