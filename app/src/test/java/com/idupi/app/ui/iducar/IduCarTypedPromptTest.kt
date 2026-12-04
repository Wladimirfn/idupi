package com.idupi.app.ui.iducar

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarTypedPromptTest {

    @Test
    fun `normalize trims the prompt and keeps its inner spaces`() {
        assertEquals("Hola IDUPI", IduCarTypedPromptPolicy.normalize("  Hola IDUPI  "))
        assertEquals("llevame al mall", IduCarTypedPromptPolicy.normalize(" llevame al mall\n"))
    }

    @Test
    fun `normalize ignores empty and blank input`() {
        assertNull(IduCarTypedPromptPolicy.normalize(null))
        assertNull(IduCarTypedPromptPolicy.normalize(""))
        assertNull(IduCarTypedPromptPolicy.normalize("   "))
        assertNull(IduCarTypedPromptPolicy.normalize("\t\n"))
    }

    @Test
    fun `submitted log line carries the length and never the text`() {
        val prompt = "llevame a Puerto Montt"
        val line = IduCarTypedPromptPolicy.submittedLogLine(prompt)
        assertEquals("typed prompt: submitted len=22", line)
        assertFalse(line.contains("Puerto"))
    }

    @Test
    fun `opened log line is the fixed message`() {
        assertEquals("typed prompt: phone input opened", IduCarTypedPromptPolicy.OPENED_LOG)
    }

    @Test
    fun `bus rejects blank input`() {
        assertFalse(IduCarTypedPromptBus.submit("   "))
        assertFalse(IduCarTypedPromptBus.submit(""))
    }

    @Test
    fun `bus hands the trimmed prompt to the cockpit host`() = runBlocking {
        val received = async(start = CoroutineStart.UNDISPATCHED) {
            IduCarTypedPromptBus.prompts.first()
        }
        assertTrue(IduCarTypedPromptBus.submit("  Hola IDUPI  "))
        assertEquals("Hola IDUPI", received.await())
    }
}
