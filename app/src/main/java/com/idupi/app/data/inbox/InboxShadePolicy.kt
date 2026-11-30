package com.idupi.app.data.inbox

/** Transport outcome. It does not decide whether Android keeps the original. */
enum class InboxUploadOutcome { ACCEPTED, QUEUED, DISCARDED }

/**
 * Removing the original requires a durable copy and active bubble routing
 * (or a silenced conversation inside IDUPI). Without them, the original app
 * remains the shade fallback.
 */
object InboxShadePolicy {

    fun shouldCancel(
        saved: Boolean,
        bubbleCanShow: Boolean,
        clearCaptured: Boolean,
        silenced: Boolean = false,
    ): Boolean = saved && (silenced || (bubbleCanShow && clearCaptured))
}
