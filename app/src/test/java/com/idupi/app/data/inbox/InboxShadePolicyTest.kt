package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Test

class InboxShadePolicyTest {
    @Test
    fun `only a saved capture shown by the bubble can replace the source notification`() {
        for (saved in listOf(false, true)) {
            for (shown in listOf(false, true)) {
                for (enabled in listOf(false, true)) {
                    assertEquals(
                        saved && shown && enabled,
                        InboxShadePolicy.shouldCancel(saved, shown, enabled),
                    )
                }
            }
        }
    }

    @Test
    fun `a saved silenced conversation leaves the shade regardless of bubble visibility`() {
        assertEquals(false, InboxShadePolicy.shouldCancel(saved = false, bubbleCanShow = false, clearCaptured = false, silenced = true))
        assertEquals(true, InboxShadePolicy.shouldCancel(saved = true, bubbleCanShow = false, clearCaptured = false, silenced = true))
    }
}
