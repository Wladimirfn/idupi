package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarReplyDialogTest {

    // --- Copy -----------------------------------------------------------------

    @Test
    fun `the offer question uses the owner's exact wording`() {
        assertEquals(
            "¿Respondes tú o respondo con: Hola, ¿cómo estás?",
            IduCarReplyDialog.offerQuestion("Hola, ¿cómo estás?"),
        )
    }

    @Test
    fun `the offer question never doubles the closing punctuation`() {
        assertEquals(
            "¿Respondes tú o respondo con: Ya voy?",
            IduCarReplyDialog.offerQuestion("Ya voy."),
        )
    }

    @Test
    fun `the confirm question uses the owner's exact wording`() {
        assertEquals(
            "¿Envío: Nos vemos mañana? Sí o no",
            IduCarReplyDialog.confirmQuestion("Nos vemos mañana."),
        )
    }

    @Test
    fun `a suggestion keeps only its first sentence`() {
        assertEquals(
            "Hola, ¿cómo estás?",
            IduCarReplyDialog.sanitizeSuggestion("Hola, ¿cómo estás? Nos vemos luego."),
        )
    }

    @Test
    fun `a suggestion loses wrapping quotes and extra whitespace`() {
        assertEquals(
            "Ya voy.",
            IduCarReplyDialog.sanitizeSuggestion("  \"Ya   voy.\"  "),
        )
    }

    @Test
    fun `a very long suggestion is cut short`() {
        val long = "a".repeat(400)
        assertTrue(IduCarReplyDialog.sanitizeSuggestion(long).length <= 140)
    }

    // --- Start ----------------------------------------------------------------

    @Test
    fun `a stored suggestion starts the offer`() {
        val step = IduCarReplyDialog.start("Ya voy")
        assertEquals(IduCarReplyStage.OFFER, step.to)
        assertEquals(IduCarReplyAction.SPEAK_OFFER, step.action)
        assertEquals(null, step.from)
    }

    @Test
    fun `no suggestion starts at dictation`() {
        val step = IduCarReplyDialog.start("   ")
        assertEquals(IduCarReplyStage.DICTATE, step.to)
        assertEquals(IduCarReplyAction.SPEAK_DICTATE, step.action)
    }

    // --- Offer ----------------------------------------------------------------

    @Test
    fun `every offer synonym sends the suggestion`() {
        listOf("recomendado", "la recomendada", "sí", "Si,", "envíala", "dale").forEach { spoken ->
            assertEquals(
                spoken,
                IduCarReplyAction.SEND_SUGGESTION,
                IduCarReplyDialog.onOffer(spoken).action,
            )
        }
    }

    @Test
    fun `choosing to answer personally asks what to say`() {
        listOf("respondo yo", "yo", "Yo respondo").forEach { spoken ->
            assertEquals(
                spoken,
                IduCarReplyAction.SPEAK_DICTATE,
                IduCarReplyDialog.onOffer(spoken).action,
            )
        }
    }

    @Test
    fun `cancel says listo`() {
        listOf("no", "cancelar").forEach { spoken ->
            assertEquals(
                spoken,
                IduCarReplyAction.SPEAK_LISTO,
                IduCarReplyDialog.onOffer(spoken).action,
            )
        }
    }

    @Test
    fun `silence or an unknown answer stops quietly`() {
        listOf("", "   ", "tal vez mañana").forEach { spoken ->
            assertEquals(
                spoken,
                IduCarReplyAction.STOP,
                IduCarReplyDialog.onOffer(spoken).action,
            )
        }
    }

    // --- Dictation and cleaning ----------------------------------------------

    @Test
    fun `a dictated utterance is sent to the cleaner`() {
        val step = IduCarReplyDialog.onDictation("hola como estas")
        assertEquals(IduCarReplyStage.CLEANING, step.to)
        assertEquals(IduCarReplyAction.CLEAN, step.action)
    }

    @Test
    fun `empty dictation stops without cleaning`() {
        val step = IduCarReplyDialog.onDictation("   ")
        assertEquals(IduCarReplyStage.FINISHED, step.to)
        assertEquals(IduCarReplyAction.STOP, step.action)
    }

    @Test
    fun `a cleaned text is read back for confirmation`() {
        val step = IduCarReplyDialog.onCleaned("Hola, ¿cómo estás?")
        assertEquals(IduCarReplyStage.CONFIRM, step.to)
        assertEquals(IduCarReplyAction.SPEAK_CONFIRM, step.action)
        assertEquals(0, step.attempt)
    }

    @Test
    fun `empty cleaned text stops`() {
        assertEquals(
            IduCarReplyAction.STOP,
            IduCarReplyDialog.onCleaned(" ").action,
        )
    }

    // --- Confirmation ---------------------------------------------------------

    @Test
    fun `yes sends the cleaned text`() {
        assertEquals(
            IduCarReplyAction.SEND_CLEANED,
            IduCarReplyDialog.onConfirm(0, "sí").action,
        )
    }

    @Test
    fun `no reports that nothing was sent`() {
        assertEquals(
            IduCarReplyAction.SPEAK_NOT_SENT,
            IduCarReplyDialog.onConfirm(0, "no").action,
        )
    }

    @Test
    fun `an unclear confirmation asks once more`() {
        val step = IduCarReplyDialog.onConfirm(0, "quizás")
        assertEquals(IduCarReplyAction.SPEAK_CONFIRM, step.action)
        assertEquals(IduCarReplyStage.CONFIRM, step.to)
        assertEquals(1, step.attempt)
    }

    @Test
    fun `a second unclear confirmation stops`() {
        assertEquals(
            IduCarReplyAction.STOP,
            IduCarReplyDialog.onConfirm(1, "quizás").action,
        )
    }

    // --- Logging --------------------------------------------------------------

    @Test
    fun `the log line carries only the transition`() {
        assertEquals(
            "reply dialog: start → offer",
            IduCarReplyDialog.logLine(IduCarReplyDialog.start("Ya voy")),
        )
        assertEquals(
            "reply dialog: offer → dictate",
            IduCarReplyDialog.logLine(IduCarReplyStage.OFFER, IduCarReplyStage.DICTATE),
        )
        assertEquals(
            "reply dialog: clean → confirm",
            IduCarReplyDialog.logLine(IduCarReplyStage.CLEANING, IduCarReplyStage.CONFIRM),
        )
    }

    // --- Whole flow -----------------------------------------------------------

    @Test
    fun `recommended flow offer to send never dictates`() {
        val offer = IduCarReplyDialog.start("Ya voy")
        val send = IduCarReplyDialog.onOffer("la recomendada")
        assertEquals(IduCarReplyStage.OFFER, offer.to)
        assertEquals(IduCarReplyStage.FINISHED, send.to)
        assertEquals(IduCarReplyAction.SEND_SUGGESTION, send.action)
    }

    @Test
    fun `personal flow offer to dictation to confirmation to send`() {
        val offer = IduCarReplyDialog.start("Ya voy")
        val dictate = IduCarReplyDialog.onOffer("respondo yo")
        val clean = IduCarReplyDialog.onDictation("hola como estas")
        val confirm = IduCarReplyDialog.onCleaned("Hola, ¿cómo estás?")
        val send = IduCarReplyDialog.onConfirm(confirm.attempt, "sí")

        assertEquals(IduCarReplyStage.OFFER, offer.to)
        assertEquals(IduCarReplyStage.DICTATE, dictate.to)
        assertEquals(IduCarReplyStage.CLEANING, clean.to)
        assertEquals(IduCarReplyStage.CONFIRM, confirm.to)
        assertEquals(IduCarReplyStage.FINISHED, send.to)
        assertEquals(IduCarReplyAction.SEND_CLEANED, send.action)
    }

    @Test
    fun `a negation never sends the suggestion`() {
        listOf("no, la recomendada no", "no la envíes", "no dale", "nunca la recomendada").forEach {
            assertEquals(it, IduCarReplyChoice.CANCEL, IduCarReplyDialog.offerChoice(it))
        }
        assertEquals(IduCarReplyChoice.DICTATE, IduCarReplyDialog.offerChoice("no, respondo yo"))
        assertEquals(IduCarReplyChoice.SEND_SUGGESTION, IduCarReplyDialog.offerChoice("la recomendada"))
    }

    @Test
    fun `a negated confirmation does not send`() {
        assertEquals(IduCarReplyChoice.NO, IduCarReplyDialog.confirmChoice("no lo envíes"))
        assertEquals(IduCarReplyChoice.YES, IduCarReplyDialog.confirmChoice("sí"))
    }
}
