package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Voice approval answer classifier (agent direct actions T2). The three real
 * utterances from the owner's phone are the first test: "envía" and "enviar"
 * approve, "elimina enviar" rejects, and none of them is ever typed.
 */
class ApprovalAnswerClassifierTest {

    private fun classify(text: String): ApprovalAnswer = ApprovalAnswerClassifier.classify(text)

    @Test
    fun `the three real utterances decide correctly`() {
        assertEquals(ApprovalAnswer.Approve, classify("envía"))
        assertEquals(ApprovalAnswer.Approve, classify("enviar"))
        assertEquals(ApprovalAnswer.Reject, classify("elimina enviar"))
    }

    @Test
    fun `approval vocabulary is accent and case insensitive`() {
        listOf(
            "sí", "si", "SÍ", "dale", "ok", "okay", "vale", "listo", "hazlo",
            "confirmo", "apruebo", "envía", "envia", "enviar", "envíalo",
            "envialo", "mándalo", "mandalo", "manda", "send",
        ).forEach { answer ->
            assertEquals("'$answer' approves", ApprovalAnswer.Approve, classify(answer))
        }
        assertEquals(ApprovalAnswer.Approve, classify("Sí, dale."))
        assertEquals(ApprovalAnswer.Approve, classify("Enviar el mensaje"))
        assertEquals(ApprovalAnswer.Approve, classify("¡Sí! 🥰"))
    }

    @Test
    fun `rejection vocabulary wins over a later approval word`() {
        listOf(
            "no", "nop", "cancela", "cancelar", "elimina", "borra", "bórralo",
            "para", "detente", "olvídalo", "rechaza",
        ).forEach { answer ->
            assertEquals("'$answer' rejects", ApprovalAnswer.Reject, classify(answer))
        }
        assertEquals(ApprovalAnswer.Reject, classify("no, dale"))
        assertEquals(ApprovalAnswer.Reject, classify("ELIMINA ENVIAR"))
        assertEquals(ApprovalAnswer.Reject, classify("No ❤️"))
    }

    @Test
    fun `an explicit edit prefix keeps only the text to append`() {
        assertEquals(
            ApprovalAnswer.Edit("que llego a las 8"),
            classify("agrega que llego a las 8"),
        )
        assertEquals(
            ApprovalAnswer.Edit("que llego a las 8"),
            classify("Agrega: que llego a las 8"),
        )
        assertEquals(
            ApprovalAnswer.Edit("nos vemos mañana"),
            classify("añade nos vemos mañana"),
        )
        assertEquals(ApprovalAnswer.Edit("nos vemos"), classify("AÑADE: nos vemos"))
        assertEquals(ApprovalAnswer.Edit("hola"), classify("escribe hola"))
        assertEquals(ApprovalAnswer.Edit("una nota"), classify("pon una nota"))
        assertEquals(ApprovalAnswer.Edit("algo"), classify("agrega algo"))
    }

    @Test
    fun `a bare prefix or any other sentence is unclear`() {
        assertEquals(ApprovalAnswer.Unclear, classify("agrega"))
        assertEquals(ApprovalAnswer.Unclear, classify("agrega ,"))
        assertEquals(ApprovalAnswer.Unclear, classify("agrégale que llego"))
        assertEquals(ApprovalAnswer.Unclear, classify("y una nota"))
        assertEquals(ApprovalAnswer.Unclear, classify("léemelo"))
        assertEquals(ApprovalAnswer.Unclear, classify(""))
        assertEquals(ApprovalAnswer.Unclear, classify("   "))
        assertEquals(ApprovalAnswer.Unclear, classify("por favor envíalo"))
    }
}
