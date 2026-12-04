package com.idupi.app.data.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarReplyDraftPolicyTest {

    @Test
    fun `the draft prompt names the sender, the app and the message`() {
        val prompt = CarReplyDraftPolicy.draftPrompt(
            senderLabel = "Ana",
            appLabel = "WhatsApp",
            message = "¿Llegas a las ocho?",
        )
        assertTrue(prompt.contains("Ana"))
        assertTrue(prompt.contains("WhatsApp"))
        assertTrue(prompt.contains("¿Llegas a las ocho?"))
        assertTrue(prompt.contains("Una sola frase"))
    }

    @Test
    fun `the draft instruction forbids extra content`() {
        assertTrue(CarReplyDraftPolicy.DRAFT_SYSTEM_INSTRUCTION.contains("una sola frase"))
        assertTrue(CarReplyDraftPolicy.DRAFT_SYSTEM_INSTRUCTION.contains("sin comillas"))
    }

    @Test
    fun `the cleanup instruction freezes meaning and adds nothing`() {
        assertTrue(CarReplyDraftPolicy.CLEANUP_SYSTEM_INSTRUCTION.contains("significado exacto"))
        assertTrue(CarReplyDraftPolicy.CLEANUP_SYSTEM_INSTRUCTION.contains("no agregues"))
        assertTrue(CarReplyDraftPolicy.CLEANUP_SYSTEM_INSTRUCTION.contains("gramática"))
    }

    @Test
    fun `the cleanup prompt carries only the dictated text`() {
        val prompt = CarReplyDraftPolicy.cleanupPrompt("  hola como estas  ")
        assertTrue(prompt.endsWith("hola como estas"))
    }

    @Test
    fun `generated text loses wrapping quotes and label prefixes`() {
        assertEquals(
            "Nos vemos mañana",
            CarReplyDraftPolicy.normalizeGenerated("\"Respuesta: Nos vemos mañana\""),
        )
    }

    @Test
    fun `generated text is flattened to one line`() {
        assertEquals(
            "Sí, claro",
            CarReplyDraftPolicy.normalizeGenerated("  Sí, \n  claro  "),
        )
    }

    @Test
    fun `blank generated text stays blank`() {
        assertEquals("", CarReplyDraftPolicy.normalizeGenerated("   "))
    }
}
