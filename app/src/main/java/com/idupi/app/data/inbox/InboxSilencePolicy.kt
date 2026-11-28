package com.idupi.app.data.inbox

/**
 * Capture-time silence rule (polish round T1).
 *
 * "Silenciar en IDUPI" is "read but never alert": the capture still reaches the
 * PC, stored already analyzed for the conversation digest, but it never pops a
 * bubble. The owner's own line is a style sample (notification-flow T10), so it
 * is never marked silent even when the conversation is.
 */
object InboxSilencePolicy {

    fun digestOnly(fromOwner: Boolean, silenced: Boolean): Boolean =
        !fromOwner && silenced
}
