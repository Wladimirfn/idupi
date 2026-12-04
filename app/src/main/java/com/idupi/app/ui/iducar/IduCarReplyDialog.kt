package com.idupi.app.ui.iducar

import java.text.Normalizer

/**
 * R9d: stages of the spoken reply dialog that follows a message read aloud in
 * the car. The stage travels inside [PendingVoiceReply] so the existing capture
 * stack knows what the next utterance means.
 */
internal enum class IduCarReplyStage(val wire: String) {
    /** The suggestion is offered: "¿Respondes tú o respondo con: …?". */
    OFFER("offer"),

    /** The driver chose to dictate their own reply. */
    DICTATE("dictate"),

    /** The dictated text is being cleaned by the assistant. */
    CLEANING("clean"),

    /** The cleaned text is read back for a yes/no confirmation. */
    CONFIRM("confirm"),

    /** The dialog ended; nothing else is expected. */
    FINISHED("done"),
}

/** What the host must do with the next [IduCarReplyStep]. */
internal enum class IduCarReplyAction {
    SPEAK_OFFER,
    SPEAK_DICTATE,
    SPEAK_CONFIRM,
    SPEAK_LISTO,
    SPEAK_NOT_SENT,
    SEND_SUGGESTION,
    SEND_CLEANED,
    CLEAN,
    STOP,
}

/**
 * One pure transition: where the dialog was, where it goes, and the single
 * device action the host performs. [attempt] is the confirmation retry count
 * carried into the next CONFIRM capture.
 */
internal data class IduCarReplyStep(
    val from: IduCarReplyStage?,
    val to: IduCarReplyStage,
    val action: IduCarReplyAction,
    val attempt: Int = 0,
)

/**
 * R9d: pure state machine for the car reply dialog.
 *
 * The host only speaks, listens, cleans and sends; every decision about what a
 * spoken word means lives here and is unit tested. Nothing in this file touches
 * Android, and no method ever returns or logs the driver's words.
 *
 * Flow:
 *  - offer → "recomendado" / "sí" / "envíala" / "dale" sends the suggestion;
 *  - offer → "respondo yo" / "yo" asks what to say, then the host cleans the
 *    dictated text and asks for confirmation;
 *  - offer → "no" / "cancelar" says "Listo."; silence or anything else stops
 *    quietly;
 *  - confirm → "sí" sends the cleaned text, "no" says "No lo envié.", and any
 *    other word asks once more before stopping.
 */
internal object IduCarReplyDialog {

    const val DICTATE_QUESTION = "¿Qué quieres decir?"
    const val LISTO_LINE = "Listo."
    const val NOT_SENT_LINE = "No lo envié."

    /** A spoken suggestion longer than this is cut so the question stays short. */
    private const val MAX_SUGGESTION_CHARS = 140
    private const val MAX_CONFIRM_CHARS = 240

    /** Starts the dialog; a blank suggestion goes straight to dictation. */
    fun start(suggestion: String): IduCarReplyStep =
        if (sanitizeSuggestion(suggestion).isBlank()) {
            IduCarReplyStep(null, IduCarReplyStage.DICTATE, IduCarReplyAction.SPEAK_DICTATE)
        } else {
            IduCarReplyStep(null, IduCarReplyStage.OFFER, IduCarReplyAction.SPEAK_OFFER)
        }

    /** Exact copy requested by the owner: "¿Respondes tú o respondo con: X?". */
    fun offerQuestion(suggestion: String): String =
        "¿Respondes tú o respondo con: ${questionText(sanitizeSuggestion(suggestion))}?"

    /** Exact copy requested by the owner: "¿Envío: X? Sí o no". */
    fun confirmQuestion(cleaned: String): String =
        "¿Envío: ${confirmText(cleaned)}? Sí o no"

    fun onOffer(spoken: String): IduCarReplyStep = when (offerChoice(spoken)) {
        IduCarReplyChoice.SEND_SUGGESTION ->
            IduCarReplyStep(IduCarReplyStage.OFFER, IduCarReplyStage.FINISHED, IduCarReplyAction.SEND_SUGGESTION)

        IduCarReplyChoice.DICTATE ->
            IduCarReplyStep(IduCarReplyStage.OFFER, IduCarReplyStage.DICTATE, IduCarReplyAction.SPEAK_DICTATE)

        IduCarReplyChoice.CANCEL ->
            IduCarReplyStep(IduCarReplyStage.OFFER, IduCarReplyStage.FINISHED, IduCarReplyAction.SPEAK_LISTO)

        else ->
            IduCarReplyStep(IduCarReplyStage.OFFER, IduCarReplyStage.FINISHED, IduCarReplyAction.STOP)
    }

    fun onDictation(spoken: String): IduCarReplyStep =
        if (spoken.isBlank()) {
            IduCarReplyStep(IduCarReplyStage.DICTATE, IduCarReplyStage.FINISHED, IduCarReplyAction.STOP)
        } else {
            IduCarReplyStep(IduCarReplyStage.DICTATE, IduCarReplyStage.CLEANING, IduCarReplyAction.CLEAN)
        }

    fun onCleaned(cleaned: String): IduCarReplyStep =
        if (cleaned.isBlank()) {
            IduCarReplyStep(IduCarReplyStage.CLEANING, IduCarReplyStage.FINISHED, IduCarReplyAction.STOP)
        } else {
            IduCarReplyStep(IduCarReplyStage.CLEANING, IduCarReplyStage.CONFIRM, IduCarReplyAction.SPEAK_CONFIRM)
        }

    fun onConfirm(attempt: Int, spoken: String): IduCarReplyStep {
        val normalizedAttempt = attempt.coerceAtLeast(0)
        return when (confirmChoice(spoken)) {
            IduCarReplyChoice.YES ->
                IduCarReplyStep(IduCarReplyStage.CONFIRM, IduCarReplyStage.FINISHED, IduCarReplyAction.SEND_CLEANED)

            IduCarReplyChoice.NO ->
                IduCarReplyStep(IduCarReplyStage.CONFIRM, IduCarReplyStage.FINISHED, IduCarReplyAction.SPEAK_NOT_SENT)

            IduCarReplyChoice.RETRY ->
                if (normalizedAttempt >= 1) {
                    // The second unrecognized answer stops quietly.
                    IduCarReplyStep(IduCarReplyStage.CONFIRM, IduCarReplyStage.FINISHED, IduCarReplyAction.STOP)
                } else {
                    IduCarReplyStep(
                        IduCarReplyStage.CONFIRM,
                        IduCarReplyStage.CONFIRM,
                        IduCarReplyAction.SPEAK_CONFIRM,
                        attempt = normalizedAttempt + 1,
                    )
                }

            else ->
                IduCarReplyStep(IduCarReplyStage.CONFIRM, IduCarReplyStage.FINISHED, IduCarReplyAction.STOP)
        }
    }

    /**
     * The driver's answer to the offer. Recognition is accent-insensitive and
     * punctuation-insensitive: "sí", "Si," and "SÍ" all mean the same.
     */
    fun offerChoice(spoken: String): IduCarReplyChoice {
        val text = normalize(spoken)
        if (text.isEmpty()) return IduCarReplyChoice.IGNORE
        val words = text.split(' ')
        val sendWords = setOf("recomendado", "recomendada", "enviala", "dale")
        // Order matters: "respondo yo" wins, then any negation cancels, and only
        // then a send word sends. "No, la recomendada no" must never send.
        return when {
            text == "yo" || text == "respondo yo" ||
                text.contains("respondo yo") || text.contains("yo respondo") ->
                IduCarReplyChoice.DICTATE

            words.any { it in NEGATION_WORDS } || text.contains("cancelar") ->
                IduCarReplyChoice.CANCEL

            text == "si" || text == "la recomendada" || words.any { it in sendWords } ->
                IduCarReplyChoice.SEND_SUGGESTION

            else -> IduCarReplyChoice.IGNORE
        }
    }

    /** The driver's answer to "¿Envío: X? Sí o no". */
    fun confirmChoice(spoken: String): IduCarReplyChoice {
        val text = normalize(spoken)
        val words = text.split(' ')
        return when {
            text in YES_WORDS -> IduCarReplyChoice.YES
            words.any { it in NEGATION_WORDS } -> IduCarReplyChoice.NO
            text in NO_WORDS -> IduCarReplyChoice.NO
            else -> IduCarReplyChoice.RETRY
        }
    }

    /**
     * Keeps the spoken suggestion short: one line, one sentence, no wrapping
     * quotes, at most [MAX_SUGGESTION_CHARS] characters.
     */
    fun sanitizeSuggestion(raw: String): String {
        val cleaned = raw.replace(WHITESPACE, " ").trim().trim('"', '\'', '“', '”', '«', '»').trim()
        if (cleaned.isEmpty()) return ""
        val end = cleaned.indexOfFirst { it == '.' || it == '!' || it == '?' }
        val sentence = if (end >= 0) cleaned.substring(0, end + 1).trim() else cleaned
        return if (sentence.length > MAX_SUGGESTION_CHARS) {
            sentence.take(MAX_SUGGESTION_CHARS).trimEnd()
        } else {
            sentence
        }
    }

    /** Content-free transition line: "reply dialog: offer → dictate". */
    fun logLine(step: IduCarReplyStep): String = logLine(step.from, step.to)

    fun logLine(from: IduCarReplyStage?, to: IduCarReplyStage): String =
        "reply dialog: ${from?.wire ?: "start"} → ${to.wire}"

    private fun questionText(suggestion: String): String {
        val stripped = suggestion.trimEnd('.', '!', '?', '…', ',', ';').trim()
        return stripped.ifEmpty { suggestion }
    }

    private fun confirmText(cleaned: String): String {
        val singleLine = cleaned.replace(WHITESPACE, " ").trim()
        val stripped = singleLine.trimEnd('.', '!', '?', '…', ',', ';').trim()
        val shown = stripped.ifEmpty { singleLine }
        return if (shown.length > MAX_CONFIRM_CHARS) shown.take(MAX_CONFIRM_CHARS).trimEnd() else shown
    }

    private fun normalize(raw: String): String =
        Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .replace(NON_WORD, " ")
            .replace(WHITESPACE, " ")
            .trim()

    private val WHITESPACE = Regex("\\s+")
    private val COMBINING_MARKS = Regex("\\p{M}+")
    private val NON_WORD = Regex("[^a-z0-9 ]")

    private val YES_WORDS = setOf("si", "dale", "enviala", "correcto", "vale", "ok")
    private val NO_WORDS = setOf("no", "cancelar")
    private val NEGATION_WORDS = setOf("no", "nunca", "tampoco")
}

/** What a single utterance means, independent of the dialog stage. */
internal enum class IduCarReplyChoice {
    SEND_SUGGESTION,
    DICTATE,
    CANCEL,
    YES,
    NO,
    RETRY,
    IGNORE,
}
