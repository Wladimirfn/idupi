package com.idupi.app.data.phone.bubble

import android.os.SystemClock
import android.util.Log

/**
 * Process-wide bridge between the Alertas "Abrir" button and the bubble
 * (alert actions T5 follow-up).
 *
 * "Abrir" is a notification-like action, so it never opens the agent panel.
 * The offer is stored as pending with its source package and a 60 s expiry:
 * the tap happens while IDUPI is still in front, so the overlay cannot show
 * the chip yet. The overlay claims the offer when the target app is in the
 * foreground and the bubble is ready; a new offer replaces an older pending
 * one. No message text is ever logged.
 */
object SuggestionBubbleHost {

    private const val TAG = "IdupiBubble"

    private val lock = Any()

    private var listener: (() -> Unit)? = null
    private var pending: SuggestionOffer? = null

    /** The overlay can try to consume the pending offer right now. */
    fun attach(listener: () -> Unit) {
        synchronized(lock) { this.listener = listener }
        Log.i(TAG, "bubble listener attached")
        listener.invoke()
    }

    fun detach() {
        synchronized(lock) { listener = null }
    }

    /**
     * Stores one suggestion for the bubble. The offer stays pending even when
     * no overlay is attached or it cannot show it yet.
     */
    fun offer(
        text: String,
        packageName: String,
        app: String = "",
        conversation: String = "",
        nowMillis: Long = SystemClock.uptimeMillis(),
    ): Boolean {
        val offer = SuggestionOfferPolicy.create(
            text = text,
            packageName = packageName,
            nowMillis = nowMillis,
            app = app,
            conversation = conversation,
        )
        if (offer == null) {
            Log.i(TAG, "offer received: blank, dropped")
            return false
        }
        Log.i(TAG, "offer received package=${offer.packageName}")
        val wake = synchronized(lock) {
            pending = offer
            listener
        }
        Log.i(TAG, "pending stored expiryMs=${SuggestionOfferPolicy.EXPIRY_MILLIS}")
        wake?.invoke()
        return true
    }

    fun peek(): SuggestionOffer? = synchronized(lock) { pending }

    /** Claims [offer] for display; false when a newer offer replaced it. */
    fun takeIfSame(offer: SuggestionOffer): Boolean = synchronized(lock) {
        if (pending != offer) return false
        pending = null
        true
    }

    /** Removes [offer] only when it is still the pending one. */
    fun dropIfSame(offer: SuggestionOffer): Boolean = synchronized(lock) {
        if (pending != offer) return false
        pending = null
        true
    }

    fun clear() {
        synchronized(lock) { pending = null }
    }

    fun isAttached(): Boolean = synchronized(lock) { listener != null }
}
