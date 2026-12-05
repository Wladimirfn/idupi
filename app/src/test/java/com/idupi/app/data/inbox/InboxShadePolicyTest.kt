package com.idupi.app.data.inbox

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B1 shade decision matrix: filtered captures leave the shade, protected
 * system notifications never do, and VIP always keeps its system notification.
 */
class InboxShadePolicyTest {

    private fun candidate(
        saved: Boolean = true,
        filtered: Boolean = false,
        clearCaptured: Boolean = false,
        hideFiltered: Boolean = true,
        vip: Boolean = false,
        ownPackage: Boolean = false,
        ongoing: Boolean = false,
        foregroundService: Boolean = false,
        category: String? = "msg",
        securityCode: Boolean = false,
    ) = InboxShadeCandidate(
        saved = saved,
        filtered = filtered,
        clearCaptured = clearCaptured,
        hideFiltered = hideFiltered,
        vip = vip,
        isOwnPackage = ownPackage,
        isOngoing = ongoing,
        isForegroundService = foregroundService,
        category = category,
        looksLikeSecurityCode = securityCode,
    )

    @Test
    fun `a filtered capture leaves the shade when the filter switch is on`() {
        assertEquals(InboxShadeAction.CANCEL, InboxShadePolicy.decide(candidate(filtered = true)))
    }

    @Test
    fun `the filter switch off keeps filtered captures visible even when captures are cleared`() {
        assertEquals(
            InboxShadeAction.KEEP,
            InboxShadePolicy.decide(
                candidate(filtered = true, hideFiltered = false, clearCaptured = true),
            ),
        )
    }

    @Test
    fun `a capture is removed when the owner clears captured notifications`() {
        assertEquals(
            InboxShadeAction.CANCEL,
            InboxShadePolicy.decide(candidate(filtered = false, clearCaptured = true)),
        )
        assertEquals(
            InboxShadeAction.KEEP,
            InboxShadePolicy.decide(candidate(filtered = false, clearCaptured = false)),
        )
    }

    @Test
    fun `nothing is removed without a durable copy`() {
        assertEquals(
            InboxShadeAction.KEEP,
            InboxShadePolicy.decide(
                candidate(saved = false, filtered = true, clearCaptured = true),
            ),
        )
    }

    @Test
    fun `a VIP source is never removed from the shade`() {
        for (filtered in listOf(false, true)) {
            for (clear in listOf(false, true)) {
                assertEquals(
                    InboxShadeAction.KEEP,
                    InboxShadePolicy.decide(
                        candidate(vip = true, filtered = filtered, clearCaptured = clear),
                    ),
                )
            }
        }
    }

    @Test
    fun `IDUPI's own notifications are never removed`() {
        assertEquals(
            InboxShadeAction.KEEP,
            InboxShadePolicy.decide(
                candidate(ownPackage = true, filtered = true, clearCaptured = true),
            ),
        )
    }

    @Test
    fun `ongoing and foreground-service notifications are never removed`() {
        assertTrue(
            InboxShadePolicy.decide(
                candidate(ongoing = true, filtered = true, clearCaptured = true),
            ) == InboxShadeAction.KEEP,
        )
        assertTrue(
            InboxShadePolicy.decide(
                candidate(foregroundService = true, filtered = true, clearCaptured = true),
            ) == InboxShadeAction.KEEP,
        )
    }

    @Test
    fun `system categories are never removed`() {
        for (category in listOf(
            "call", "alarm", "navigation", "media", "transport", "service", "system", "event",
        )) {
            assertEquals(
                "category $category must stay",
                InboxShadeAction.KEEP,
                InboxShadePolicy.decide(
                    candidate(category = category, filtered = true, clearCaptured = true),
                ),
            )
        }
    }

    @Test
    fun `verification codes stay visible even in a followed mail app`() {
        assertTrue(
            InboxShadePolicy.looksLikeSecurityCode(
                "Banco",
                "Tu código de verificación es 482913",
            ),
        )
        assertFalse(InboxShadePolicy.looksLikeSecurityCode("Ana", "Nos vemos a las 20:30"))
        assertEquals(
            InboxShadeAction.KEEP,
            InboxShadePolicy.decide(
                candidate(filtered = true, clearCaptured = true, securityCode = true),
            ),
        )
    }

    @Test
    fun `the compatibility overload ignores bubble visibility and keeps silenced captures`() {
        for (saved in listOf(false, true)) {
            assertEquals(
                saved,
                InboxShadePolicy.shouldCancel(saved, false, false, silenced = true),
            )
            assertEquals(
                saved,
                InboxShadePolicy.shouldCancel(saved, false, true, silenced = false),
            )
        }
    }
}
