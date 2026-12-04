package com.idupi.app.data.car

/**
 * R9d: prompts and output cleanup for the two assistant calls behind the car
 * reply dialog. Both use the same PC-first, local-fallback policy as the rest
 * of the car assistant; this file is pure so the wording is unit tested.
 *
 * Nothing here logs or stores the driver's dictation or the message text.
 */
object CarReplyDraftPolicy {

    /**
     * Strict one-sentence instruction for the suggested reply. The model must
     * answer with the reply itself, so the TTS question stays natural.
     */
    const val DRAFT_SYSTEM_INSTRUCTION =
        "Eres el copiloto del conductor. Redacta una respuesta breve, de una sola frase, " +
            "en español neutro y de tú. Devuelve únicamente la frase, sin comillas ni explicación."

    /**
     * Grammar and speech-to-text repair only. Meaning and length are frozen;
     * the model may never add information.
     */
    const val CLEANUP_SYSTEM_INSTRUCTION =
        "Corrige únicamente la gramática y los errores de dictado del mensaje. " +
            "Conserva el significado exacto y no agregues información. " +
            "Devuelve solo el texto corregido, sin comillas ni explicación."

    fun draftPrompt(senderLabel: String, appLabel: String, message: String): String {
        val sender = senderLabel.trim().ifBlank { "el contacto" }
        val app = appLabel.trim().ifBlank { "una app de mensajes" }
        val body = message.trim()
        return "Escribe la respuesta que el conductor puede enviar a $sender en $app. " +
            "Responde al mensaje: «$body». " +
            "Una sola frase breve, español neutro, sin comillas."
    }

    fun cleanupPrompt(dictated: String): String =
        "Corrige este mensaje dictado:\n\n${dictated.trim()}"

    /**
     * Normalizes model output so it can be embedded in a spoken question:
     * one line, no wrapping quotes, no leading label. Returns a blank string
     * when the model produced nothing usable.
     */
    fun normalizeGenerated(raw: String): String {
        val oneLine = raw.replace(Whitespace, " ").trim()
        if (oneLine.isEmpty()) return ""
        // Models often wrap the whole line in quotes and sometimes prefix a
        // label; strip both before the dialog embeds the text.
        val unquoted = oneLine.trim('"', '\'', '“', '”', '«', '»').trim()
        val withoutLabel = LABEL_PREFIX.replace(unquoted, "").trim()
        return withoutLabel
            .trim('"', '\'', '“', '”', '«', '»')
            .replace(Whitespace, " ")
            .trim()
    }

    private val Whitespace = Regex("\\s+")
    private val LABEL_PREFIX = Regex("^(respuesta|texto|mensaje)\\s*:\\s*", RegexOption.IGNORE_CASE)
}
