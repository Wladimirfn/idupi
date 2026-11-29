package com.idupi.app.data.phone.bubble

import java.text.Normalizer
import java.util.Locale

/**
 * What one spoken answer to an approval means (agent direct actions T2).
 *
 * Only an explicit decision may approve, reject or extend the message. Any
 * other sentence is unclear on purpose: the old classifier treated anything it
 * did not know as content, so "envía" and "elimina enviar" were typed into
 * WhatsApp instead of approving or rejecting.
 */
sealed interface ApprovalAnswer {

    data object Approve : ApprovalAnswer

    data object Reject : ApprovalAnswer

    /** An explicit add prefix followed by the words to append. */
    data class Edit(val text: String) : ApprovalAnswer

    data object Unclear : ApprovalAnswer
}

/**
 * Spanish approval-answer classifier.
 *
 * Matching is accent/case/punctuation/emoji insensitive. An answer is:
 * - APPROVE when its first word is a known approval verb ("sí", "dale", "ok",
 *   "envía", "enviar", "mándalo", "send", ...);
 * - REJECT when its first word is a rejection ("no", "nop", "cancela",
 *   "elimina", "borra", "para", "detente", "olvídalo", "rechaza", ...);
 * - EDIT only when it starts with an explicit add prefix ("agrega", "añade",
 *   "anade", "escribe", "pon") followed by at least one word; the returned text
 *   is exactly what follows the prefix;
 * - UNCLEAR otherwise. The caller re-asks once and then falls back to the
 *   notification; it never appends an unclear sentence.
 *
 * Rejection is checked before approval so "no, dale" and "elimina enviar"
 * reject instead of slipping through on a later word.
 */
object ApprovalAnswerClassifier {

    private val APPROVE = setOf(
        "si",
        "dale",
        "ok",
        "okay",
        "vale",
        "listo",
        "hazlo",
        "confirmo",
        "apruebo",
        "envia",
        "enviar",
        "envialo",
        "mandalo",
        "manda",
        "send",
    )

    private val REJECT = setOf(
        "no",
        "nop",
        "cancela",
        "cancelar",
        "elimina",
        "borra",
        "borralo",
        "para",
        "detente",
        "olvidalo",
        "rechaza",
    )

    /** Single-word prefixes that turn the rest of the sentence into content. */
    private val EDIT_PREFIXES = setOf("agrega", "anade", "escribe", "pon")

    fun classify(raw: String): ApprovalAnswer {
        val trimmed = raw.trim()
        val normalized = normalize(trimmed)
        if (normalized.isEmpty()) return ApprovalAnswer.Unclear
        val first = normalized.substringBefore(' ')
        if (first in REJECT) return ApprovalAnswer.Reject
        if (first in APPROVE) return ApprovalAnswer.Approve
        if (first in EDIT_PREFIXES) {
            val addition = textAfterPrefix(trimmed, first)
            return if (addition != null) ApprovalAnswer.Edit(addition) else ApprovalAnswer.Unclear
        }
        return ApprovalAnswer.Unclear
    }

    /** Case/accent/emoji/punctuation-insensitive words of [text]. */
    fun normalize(text: String): String =
        Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .trim()

    /**
     * The words after the first prefix, keeping their accents and punctuation.
     * Null when the answer is only the prefix (or punctuation after it).
     */
    private fun textAfterPrefix(raw: String, prefix: String): String? {
        val words = raw.split(WHITESPACE).filter { it.isNotEmpty() }
        if (words.size < 2) return null
        if (normalize(words.first()) != prefix) return null
        val addition = words.drop(1)
            .joinToString(" ")
            .trim()
            .trim { it.isWhitespace() || it in PUNCTUATION }
        return addition.takeIf { it.isNotEmpty() && it.any(Char::isLetterOrDigit) }
    }

    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^a-z0-9]+")
    private val WHITESPACE = Regex("\\s+")
    private const val PUNCTUATION = ".,;:!?¡¿\"'()[]{}…-–—"
}
