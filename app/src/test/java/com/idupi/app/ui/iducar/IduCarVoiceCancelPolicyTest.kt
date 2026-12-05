package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarVoiceCancelPolicyTest {

    @Test
    fun `a deliberate cancel replaces a navigation in flight`() {
        assertTrue(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.ORB_TAP))
        assertTrue(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.SWIPE))
        assertTrue(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.NEW_PROMPT))
        assertTrue(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.CANCEL_PHRASE))
    }

    @Test
    fun `an unrelated event never kills a navigation in flight`() {
        assertFalse(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.LIFECYCLE))
        assertFalse(IduCarVoiceCancelPolicy.shouldCancelNavigation(IduCarVoiceCancelReason.OTHER))
    }

    @Test
    fun `the log line carries only the reason`() {
        assertEquals(
            "voice job cancelled: reason=orb-tap",
            IduCarVoiceCancelPolicy.logLine(IduCarVoiceCancelReason.ORB_TAP),
        )
        assertEquals(
            "voice job cancelled: reason=lifecycle",
            IduCarVoiceCancelPolicy.logLine(IduCarVoiceCancelReason.LIFECYCLE),
        )
        assertEquals(
            "voice job cancelled: reason=cancel-phrase",
            IduCarVoiceCancelPolicy.logLine(IduCarVoiceCancelReason.CANCEL_PHRASE),
        )
    }

    @Test
    fun `every reason has a stable wire value`() {
        assertEquals("orb-tap", IduCarVoiceCancelReason.ORB_TAP.wire)
        assertEquals("swipe", IduCarVoiceCancelReason.SWIPE.wire)
        assertEquals("new-prompt", IduCarVoiceCancelReason.NEW_PROMPT.wire)
        assertEquals("cancel-phrase", IduCarVoiceCancelReason.CANCEL_PHRASE.wire)
        assertEquals("lifecycle", IduCarVoiceCancelReason.LIFECYCLE.wire)
        assertEquals("other", IduCarVoiceCancelReason.OTHER.wire)
        assertTrue(IduCarVoiceCancelReason.entries.all { it.wire.none(Char::isWhitespace) })
    }

    @Test
    fun `the fixed assistant cancel phrases match`() {
        listOf(
            "cancela",
            "Cancélalo",
            "cancela eso",
            "olvídalo",
            "OLVIDALO",
            "olvida eso",
            "detente",
            "Detente ya",
            "detén",
            "basta",
        ).forEach { phrase ->
            assertTrue("expected cancel: $phrase", IduCarVoiceCancelPolicy.isAssistantCancel(phrase))
        }
    }

    @Test
    fun `a normal sentence that contains a cancel word is a new question, not a cancel`() {
        listOf(
            "cancela la ruta a Osorno",
            "¿puedes cancelar mi reunión de mañana?",
            "olvídalo y dime el clima",
            "detente a comer algo",
            "busca canciones de los Beatles",
        ).forEach { phrase ->
            assertFalse("not an exact cancel: $phrase", IduCarVoiceCancelPolicy.isAssistantCancel(phrase))
        }
    }
}
