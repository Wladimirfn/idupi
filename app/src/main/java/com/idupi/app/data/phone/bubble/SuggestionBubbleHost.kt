package com.idupi.app.data.phone.bubble

/**
 * Process-wide bridge between the Alertas "Abrir" button and the bubble
 * (alert actions T5), the same shape as [BubbleRequestHost].
 *
 * "Abrir" is a notification-like action, so it never opens the agent panel:
 * when the alert is a message with a ready suggestion, the live collapsed
 * bubble arms its own chip/card. If accessibility is off, or the bubble is
 * expanded at that moment, the offer is declined and the owner keeps the
 * suggestion on the alert card.
 */
object SuggestionBubbleHost {

    private val lock = Any()

    private var handler: ((String) -> Boolean)? = null

    fun attach(handler: (String) -> Boolean) {
        synchronized(lock) { this.handler = handler }
    }

    fun detach() {
        synchronized(lock) { handler = null }
    }

    fun isAttached(): Boolean = synchronized(lock) { handler != null }

    /**
     * Hands one suggested reply to the bubble.
     *
     * @return true when a live collapsed bubble took it; false means the
     *   suggestion cannot be shown right now (accessibility off, panel open or
     *   the window could not be added) and nothing was armed.
     */
    fun offer(text: String): Boolean {
        val suggestion = text.trim()
        if (suggestion.isEmpty()) return false
        val current = synchronized(lock) { handler } ?: return false
        return current(suggestion)
    }
}
