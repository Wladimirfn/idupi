package com.idupi.app.data.calendar

import com.idupi.app.FakeCalendarStore
import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.ProposalDecisionCall
import com.idupi.app.domain.model.PhoneCalendarEvent
import com.idupi.app.domain.model.PhoneCalendarProposal
import com.idupi.app.domain.model.PhoneCalendarProposalStatus
import com.idupi.app.domain.model.PhoneCalendarRef
import com.idupi.app.domain.model.PhoneCalendarSnapshot
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.ZoneId

/**
 * A04: an insert whose decision post failed used to be eligible again after a
 * process restart, because the idempotency guard was a per-process set. These
 * tests hold one durable marker store across two reporter instances.
 */
class CalendarAutoAcceptIdempotencyTest {

    private val zone = ZoneId.of("America/Santiago")

    private val calendar = PhoneCalendarRef(
        id = "1",
        name = "Personal",
        accountType = "com.google",
        writable = true,
    )

    private val snapshot = PhoneCalendarSnapshot(
        capturedAt = "2026-11-24T12:00:00Z",
        rangeStart = "2026-11-24T12:00:00Z",
        rangeEnd = "2026-12-08T12:00:00Z",
        tzOffsetMinutes = -180,
        events = listOf(
            PhoneCalendarEvent(
                id = "e1",
                calendarId = "1",
                title = "Reunión",
                start = "2026-11-24T13:00:00Z",
                end = "2026-11-24T14:00:00Z",
            )
        ),
    )

    private fun autoProposal(eventId: String? = null) = PhoneCalendarProposal(
        id = "phr-auto-1",
        title = "Reunión",
        start = "2026-11-25T13:00:00-03:00",
        end = "2026-11-25T14:00:00-03:00",
        status = PhoneCalendarProposalStatus.APPROVED,
        autoAcceptedAt = "2026-11-24T12:00:00Z",
        eventId = eventId,
    )

    private fun reporter(
        fake: FakeIduPiClient,
        store: FakeCalendarStore,
        markers: CalendarAutoAcceptMarkerStore,
        proposals: List<PhoneCalendarProposal>,
        onAutoAccepted: (PhoneCalendarProposal) -> Unit = {},
        clock: () -> Long,
    ) = CalendarReporter(
        clientSource = FakeClientSource(fake),
        snapshotProvider = { snapshot },
        isEnabled = { true },
        canReport = { true },
        autoAcceptedProvider = { proposals },
        calendarStore = store,
        autoAcceptMarkers = markers,
        lastUsedCalendarId = { "" },
        zoneProvider = { zone },
        postProposalDecision = { id, decision, eventId ->
            fake.decidePhoneCalendarProposal(id, decision, eventId)
        },
        onAutoAccepted = onAutoAccepted,
        nowMillis = clock,
        tickMillis = 60_000L,
        minIntervalMillis = 15L * 60_000L,
        changeDebounceMillis = 30_000L,
    )

    @Test
    fun `a failed decision post retries after a restart without inserting twice`() = runTest {
        val fake = FakeIduPiClient()
        val store = FakeCalendarStore(writable = listOf(calendar))
        val markers = MemoryCalendarAutoAcceptMarkerStore()
        val proposal = autoProposal()
        fake.failProposalDecisionWith = IOException("pc off")

        val first = reporter(fake, store, markers, listOf(proposal)) {
            testScheduler.currentTime
        }
        first.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()

        assertEquals(1, store.insertCalls)
        assertEquals("ev-inserted", markers.marker(proposal.id)?.eventId)
        assertEquals(CalendarAutoAcceptMarkerState.PENDING, markers.marker(proposal.id)?.state)
        first.stop()

        // A new process: same durable marker store, same server proposal.
        fake.failProposalDecisionWith = null
        val restarted = reporter(fake, store, markers, listOf(proposal)) {
            testScheduler.currentTime
        }
        restarted.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()

        assertEquals(1, store.insertCalls)
        assertEquals(
            ProposalDecisionCall(proposal.id, PhoneCalendarProposalStatus.APPROVED, "ev-inserted"),
            fake.proposalDecisions.single(),
        )
        assertEquals(CalendarAutoAcceptMarkerState.SETTLED, markers.marker(proposal.id)?.state)
    }

    @Test
    fun `undo with a failed reject survives a restart without inserting again`() = runTest {
        val fake = FakeIduPiClient()
        val store = FakeCalendarStore(writable = listOf(calendar))
        val markers = MemoryCalendarAutoAcceptMarkerStore()
        val proposal = autoProposal()
        fake.failProposalDecisionWith = IOException("pc off")

        val first = reporter(fake, store, markers, listOf(proposal)) {
            testScheduler.currentTime
        }
        first.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()
        assertEquals(1, store.insertCalls)
        first.stop()

        val deleted = mutableListOf<String>()
        val rejected = CalendarUndo.run(
            proposalId = proposal.id,
            eventId = "ev-inserted",
            markers = markers,
            deleteEvent = { deleted += it },
            reject = {
                fake.decidePhoneCalendarProposal(
                    proposal.id,
                    PhoneCalendarProposalStatus.REJECTED,
                    null,
                )
                true
            },
        )

        assertFalse(rejected)
        assertEquals(listOf("ev-inserted"), deleted)
        assertEquals(CalendarAutoAcceptMarkerState.UNDONE, markers.marker(proposal.id)?.state)

        // The reject failed, so the server still lists the proposal APPROVED.
        fake.failProposalDecisionWith = null
        val restarted = reporter(fake, store, markers, listOf(proposal)) {
            testScheduler.currentTime
        }
        restarted.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()

        assertEquals(1, store.insertCalls)
        assertEquals(
            ProposalDecisionCall(proposal.id, PhoneCalendarProposalStatus.REJECTED, null),
            fake.proposalDecisions.single(),
        )
    }

    @Test
    fun `the normal auto-accept path inserts once and settles the marker`() = runTest {
        val fake = FakeIduPiClient()
        val store = FakeCalendarStore(writable = listOf(calendar))
        val markers = MemoryCalendarAutoAcceptMarkerStore()
        val proposal = autoProposal()
        val notices = mutableListOf<PhoneCalendarProposal>()

        val reporter = reporter(
            fake,
            store,
            markers,
            listOf(proposal),
            onAutoAccepted = { notices += it },
        ) { testScheduler.currentTime }
        reporter.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()

        assertEquals(1, store.insertCalls)
        assertEquals(
            ProposalDecisionCall(proposal.id, PhoneCalendarProposalStatus.APPROVED, "ev-inserted"),
            fake.proposalDecisions.single(),
        )
        assertEquals(CalendarAutoAcceptMarkerState.SETTLED, markers.marker(proposal.id)?.state)
        assertEquals("ev-inserted", notices.single().eventId)
    }

    @Test
    fun `a settled marker is pruned once the server carries the event id`() = runTest {
        val fake = FakeIduPiClient()
        val store = FakeCalendarStore(writable = listOf(calendar))
        val markers = MemoryCalendarAutoAcceptMarkerStore()
        val proposal = autoProposal(eventId = "ev-inserted")
        markers.put(
            proposal.id,
            CalendarAutoAcceptMarker("ev-inserted", CalendarAutoAcceptMarkerState.SETTLED),
        )

        val reporter = reporter(fake, store, markers, listOf(proposal)) {
            testScheduler.currentTime
        }
        reporter.start(backgroundScope)
        advanceTimeBy(60_001)
        runCurrent()

        assertNull(markers.marker(proposal.id))
        assertEquals(0, store.insertCalls)
        assertTrue(fake.proposalDecisions.isEmpty())
    }
}
