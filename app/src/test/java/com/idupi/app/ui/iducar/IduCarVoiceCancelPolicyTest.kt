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
    }

    @Test
    fun `every reason has a stable wire value`() {
        assertEquals("orb-tap", IduCarVoiceCancelReason.ORB_TAP.wire)
        assertEquals("swipe", IduCarVoiceCancelReason.SWIPE.wire)
        assertEquals("new-prompt", IduCarVoiceCancelReason.NEW_PROMPT.wire)
        assertEquals("lifecycle", IduCarVoiceCancelReason.LIFECYCLE.wire)
        assertEquals("other", IduCarVoiceCancelReason.OTHER.wire)
        assertTrue(IduCarVoiceCancelReason.entries.all { it.wire.none(Char::isWhitespace) })
    }
}
