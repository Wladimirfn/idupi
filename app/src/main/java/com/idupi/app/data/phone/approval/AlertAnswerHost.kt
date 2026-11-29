package com.idupi.app.data.phone.approval

import com.idupi.app.domain.model.InboxInteraction
import com.idupi.app.domain.model.InboxItem

/**
 * Process-wide presentation of a finished alert interaction (alert actions
 * follow-up): the bubble when it can show it, a normal notification otherwise.
 *
 * [AlertInteractionTurns] calls [present] once per turn when the interaction
 * reaches done/failed. The bubble overlay attaches a handler while the
 * accessibility service is bound; [com.idupi.app.IduPiApp] attaches the
 * notification fallback. A bubble handler returning false (bubble disabled,
 * keyguard, no window) falls through to the notification.
 */
object AlertAnswerHost {

    private val lock = Any()

    private var bubble: ((InboxItem, InboxInteraction) -> Boolean)? = null
    private var fallback: ((InboxItem, InboxInteraction) -> Unit)? = null

    fun attach(handler: (InboxItem, InboxInteraction) -> Boolean) {
        synchronized(lock) { bubble = handler }
    }

    fun detach() {
        synchronized(lock) { bubble = null }
    }

    fun attachFallback(handler: (InboxItem, InboxInteraction) -> Unit) {
        synchronized(lock) { fallback = handler }
    }

    /** Tests only: the app keeps the notification fallback for its lifetime. */
    fun detachFallback() {
        synchronized(lock) { fallback = null }
    }

    /** Shows the answer in the bubble or, when it declines, as a notification. */
    fun present(item: InboxItem, interaction: InboxInteraction) {
        val shown = synchronized(lock) { bubble }?.invoke(item, interaction) == true
        if (shown) return
        synchronized(lock) { fallback }?.invoke(item, interaction)
    }
}
