package com.idupi.app.data.inbox

/**
 * Copy and prompt for the "open the exact conversation" fallback (alert
 * actions follow-up): the phone agent navigates the source app to the chat the
 * alert belongs to. Pure so the exact instruction is unit-tested.
 */
object AlertOpenPrompt {

    /** Bubble line while the agent starts navigating. */
    const val OPENING = "Abriendo la conversación…"

    /**
     * The owner turn's instruction. [conversation] is the chat name and
     * [appLabel] the source app's display label.
     */
    fun text(conversation: String, appLabel: String): String {
        val chat = conversation.trim().ifEmpty { "la conversación" }
        val app = appLabel.trim().ifEmpty { "la app" }
        return "Abre la conversación «$chat» en $app y déjala abierta en pantalla. " +
            "No escribas nada."
    }
}
