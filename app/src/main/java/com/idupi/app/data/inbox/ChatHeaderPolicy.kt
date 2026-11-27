package com.idupi.app.data.inbox

import java.util.Locale

/** One visible text candidate from the active chat window, in screen pixels. */
data class HeaderCandidate(
    val id: String?,
    val text: String?,
    val topPx: Int,
    val visible: Boolean,
)

/**
 * T9/T10b: best-effort conversation title from the chat header. WhatsApp
 * exposes `conversation_contact_name`; Messenger and Instagram put the title
 * in the top band. Unknown or chrome text returns null, so the capture skips
 * the sample instead of guessing a wrong conversation.
 */
object ChatHeaderPolicy {

    /** Fraction of the screen where a chat title normally sits. */
    const val TOP_BAND_FRACTION = 0.22f

    private val WHATSAPP_TITLE_IDS = setOf("conversation_contact_name", "conversation_title")
    private val GENERIC_TITLE_IDS = setOf(
        "conversation_title",
        "chat_title",
        "toolbar_title",
        "title",
    )

    private val CHROME_TEXTS = setOf(
        "whatsapp",
        "whatsapp business",
        "messenger",
        "instagram",
        "chats",
        "mensajes",
        "llamadas",
        "estados",
        "buscar",
        "search",
        "nuevo chat",
        "new chat",
        "publicaciones",
        "reels",
        "notificaciones",
        "atrás",
        "back",
        "sala de chat",
    )

    fun conversationFor(
        appId: String,
        candidates: List<HeaderCandidate>,
        screenHeightPx: Int,
    ): String? {
        val preferredIds = if (appId == "whatsapp" || appId == "whatsapp_business") {
            WHATSAPP_TITLE_IDS
        } else {
            GENERIC_TITLE_IDS
        }
        val known = candidates
            .asSequence()
            .filter { it.visible && !it.text.isNullOrBlank() }
            .firstOrNull { titleId(it.id) in preferredIds }
            ?.text
            ?.trim()
        if (!known.isNullOrEmpty() && !isChrome(known)) return known

        val band = (screenHeightPx * TOP_BAND_FRACTION).toInt().coerceAtLeast(1)
        return candidates
            .asSequence()
            .filter { it.visible && !it.text.isNullOrBlank() && it.topPx in 0 until band }
            .map { it.text!!.trim() }
            .firstOrNull { it.isNotEmpty() && !isChrome(it) }
    }

    private fun titleId(raw: String?): String =
        raw?.substringAfterLast('/')?.lowercase(Locale.ROOT)?.trim().orEmpty()

    private fun isChrome(text: String): Boolean =
        text.lowercase(Locale.ROOT).trim() in CHROME_TEXTS
}
