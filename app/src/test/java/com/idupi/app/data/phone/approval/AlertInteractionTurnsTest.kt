package com.idupi.app.data.phone.approval

import com.idupi.app.domain.model.InboxInteraction
import com.idupi.app.domain.model.InboxInteractionStatus
import com.idupi.app.domain.model.InboxItem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Process-level bridge between an alert interaction's `turnId` and the local
 * owner-turn proof (alert actions T2). The decision table is pure; the
 * registration tests use the real [OwnerTurnRegistry] with explicit clocks.
 */
class AlertInteractionTurnsTest {

    @After
    fun tearDown() {
        AlertAnswerHost.detach()
        AlertAnswerHost.detachFallback()
        AlertInteractionTurns.clear()
        OwnerTurnRegistry.clear()
    }

    @Test
    fun `the action table registers running and removes terminal turns`() {
        assertEquals(
            AlertTurnAction.REGISTER,
            AlertInteractionTurns.actionFor(InboxInteractionStatus.RUNNING, startedHere = true),
        )
        assertEquals(
            AlertTurnAction.REMOVE,
            AlertInteractionTurns.actionFor(InboxInteractionStatus.DONE, startedHere = true),
        )
        assertEquals(
            AlertTurnAction.REMOVE,
            AlertInteractionTurns.actionFor(InboxInteractionStatus.FAILED, startedHere = true),
        )
        assertEquals(
            AlertTurnAction.IGNORE,
            AlertInteractionTurns.actionFor("", startedHere = true),
        )
        assertEquals(
            AlertTurnAction.IGNORE,
            AlertInteractionTurns.actionFor(InboxInteractionStatus.RUNNING, startedHere = false),
        )
    }

    @Test
    fun `a turn the phone started registers immediately and expires`() {
        AlertInteractionTurns.started("pat-0123456789ab", nowMillis = 1_000L)

        assertTrue(OwnerTurnRegistry.isActive("pat-0123456789ab", nowMillis = 1_001L))
        assertFalse(
            OwnerTurnRegistry.isActive(
                "pat-0123456789ab",
                nowMillis = 1_000L + 15 * 60_000L,
            )
        )
    }

    @Test
    fun `a running poll refreshes the expiry`() {
        AlertInteractionTurns.started("pat-0123456789ab", nowMillis = 1_000L)
        AlertInteractionTurns.observe(
            InboxInteraction(
                status = InboxInteractionStatus.RUNNING,
                turnId = "pat-0123456789ab",
            ),
            nowMillis = 10 * 60_000L,
        )

        assertTrue(OwnerTurnRegistry.isActive("pat-0123456789ab", nowMillis = 24 * 60_000L))
        assertFalse(OwnerTurnRegistry.isActive("pat-0123456789ab", nowMillis = 26 * 60_000L))
    }

    @Test
    fun `a terminal interaction releases the turn`() {
        AlertInteractionTurns.started("pat-0123456789ab", nowMillis = 1_000L)
        AlertInteractionTurns.observe(
            InboxInteraction(
                status = InboxInteractionStatus.DONE,
                turnId = "pat-0123456789ab",
            ),
            nowMillis = 2_000L,
        )

        assertFalse(OwnerTurnRegistry.isActive("pat-0123456789ab", nowMillis = 2_001L))
    }

    @Test
    fun `a lost POST reply still registers the turn when the item poll shows it`() {
        AlertInteractionTurns.starting("inb-0123456789ab")
        AlertInteractionTurns.observe(
            InboxItem(
                id = "inb-0123456789ab",
                interaction = InboxInteraction(
                    status = InboxInteractionStatus.RUNNING,
                    turnId = "pat-0123456789ab",
                ),
            ),
            nowMillis = 1_000L,
        )

        assertTrue(OwnerTurnRegistry.isActive("pat-0123456789ab", nowMillis = 1_001L))
    }

    @Test
    fun `a successful PC investigation clears the pending item marker`() {
        AlertInteractionTurns.starting("inb-0123456789ab")
        AlertInteractionTurns.notStarted("inb-0123456789ab")
        AlertInteractionTurns.observe(
            InboxItem(
                id = "inb-0123456789ab",
                interaction = InboxInteraction(
                    status = InboxInteractionStatus.RUNNING,
                    turnId = "pat-foreign",
                ),
            ),
            nowMillis = 1_000L,
        )

        assertFalse(OwnerTurnRegistry.isActive("pat-foreign", nowMillis = 1_001L))
    }

    @Test
    fun `an interaction the phone did not start is ignored`() {
        AlertInteractionTurns.observe(
            InboxInteraction(
                status = InboxInteractionStatus.RUNNING,
                turnId = "pat-other",
            ),
            nowMillis = 1_000L,
        )

        assertFalse(OwnerTurnRegistry.isActive("pat-other", nowMillis = 1_001L))
    }

    @Test
    fun `blank turn ids are ignored`() {
        AlertInteractionTurns.started(null, nowMillis = 1_000L)
        AlertInteractionTurns.started("   ", nowMillis = 1_000L)
        AlertInteractionTurns.observe(
            InboxInteraction(status = InboxInteractionStatus.RUNNING),
            nowMillis = 1_000L,
        )

        assertFalse(OwnerTurnRegistry.hasActiveTurn(nowMillis = 1_001L))
    }

    @Test
    fun `a finished interaction is presented once in the bubble`() {
        var bubbleCalls = 0
        var fallbackCalls = 0
        AlertAnswerHost.attach { _, _ ->
            bubbleCalls += 1
            true
        }
        AlertAnswerHost.attachFallback { _, _ -> fallbackCalls += 1 }
        AlertInteractionTurns.started("pat-0123456789ab", nowMillis = 1_000L)
        val item = InboxItem(
            id = "inb-0123456789ab",
            interaction = InboxInteraction(
                status = InboxInteractionStatus.DONE,
                instruction = "envíale el mensaje",
                answer = "Listo",
                turnId = "pat-0123456789ab",
            ),
        )

        AlertInteractionTurns.observe(item, nowMillis = 2_000L)
        AlertInteractionTurns.observe(item, nowMillis = 3_000L)

        assertEquals(1, bubbleCalls)
        assertEquals(0, fallbackCalls)
    }

    @Test
    fun `a hidden bubble presents the notification fallback`() {
        var fallbackCalls = 0
        AlertAnswerHost.attach { _, _ -> false }
        AlertAnswerHost.attachFallback { _, _ -> fallbackCalls += 1 }
        AlertInteractionTurns.started("pat-0123456789ab", nowMillis = 1_000L)

        AlertInteractionTurns.observe(
            InboxItem(
                id = "inb-0123456789ab",
                interaction = InboxInteraction(
                    status = InboxInteractionStatus.FAILED,
                    instruction = "envíale el mensaje",
                    error = "El agente no pudo completar el pedido.",
                    turnId = "pat-0123456789ab",
                ),
            ),
            nowMillis = 2_000L,
        )

        assertEquals(1, fallbackCalls)
    }
}
