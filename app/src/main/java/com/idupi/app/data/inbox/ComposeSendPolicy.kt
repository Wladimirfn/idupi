package com.idupi.app.data.inbox

/**
 * T10b compose capture state: the owner's text becomes a style sample only
 * when the field goes from non-empty to empty right after a send tap. Deleting
 * the draft or a password/read-only field never produces a sample.
 */
data class ComposeTypingState(
    val lastText: String = "",
    val sendClickedAtMillis: Long? = null,
)

data class ComposeTypingUpdate(
    val state: ComposeTypingState,
    val sentText: String? = null,
)

object ComposeSendPolicy {

    /** How long after the send tap the cleared field still counts as sent. */
    const val SEND_WINDOW_MILLIS = 5_000L

    fun onTextChanged(
        state: ComposeTypingState,
        text: String,
        editable: Boolean,
        password: Boolean,
        nowMillis: Long,
        windowMillis: Long = SEND_WINDOW_MILLIS,
    ): ComposeTypingUpdate {
        if (!editable || password) return ComposeTypingUpdate(state)
        if (text.isNotEmpty()) {
            return ComposeTypingUpdate(state.copy(lastText = text))
        }
        val clicked = state.sendClickedAtMillis
        val sent = if (
            state.lastText.isNotEmpty() &&
            clicked != null &&
            nowMillis - clicked <= windowMillis
        ) {
            state.lastText
        } else {
            null
        }
        return if (sent != null) {
            ComposeTypingUpdate(state = ComposeTypingState(), sentText = sent)
        } else {
            ComposeTypingUpdate(state = ComposeTypingState())
        }
    }

    fun onSendClicked(state: ComposeTypingState, nowMillis: Long): ComposeTypingState =
        state.copy(sendClickedAtMillis = nowMillis)
}

/** T10b: the clicked node is a send button, by id or by its label. */
object SendButtonMatcher {

    private val SEND_LABELS = setOf("send", "enviar", "enviar mensaje", "send message")

    fun isSendButton(id: String?, description: String?, text: String?): Boolean {
        val segment = id?.substringAfterLast('/')?.lowercase()?.trim().orEmpty()
        if (segment == "send" || segment == "send_button" || segment == "btn_send" ||
            segment == "send_btn" || segment == "sendbutton"
        ) {
            return true
        }
        val label = (description ?: text)?.trim()?.lowercase().orEmpty()
        return label in SEND_LABELS
    }
}
