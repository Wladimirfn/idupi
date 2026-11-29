package com.idupi.app.data.calendar

import com.idupi.app.domain.model.PhoneCalendarProposal
import com.idupi.app.domain.model.PhoneCalendarProposalStatus
import com.idupi.app.domain.model.PhoneCalendarRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId

class CalendarAutoAcceptTest {

    private val zone = ZoneId.of("America/Santiago")
    private val calendar = PhoneCalendarRef(
        id = "1",
        name = "Personal",
        accountType = "com.google",
        writable = true,
    )

    private fun proposal(
        status: String = PhoneCalendarProposalStatus.APPROVED,
        autoAcceptedAt: String? = "2026-11-24T12:00:00Z",
        eventId: String? = null,
        start: String = "2026-11-25T13:00:00-03:00",
        end: String = "2026-11-25T14:00:00-03:00",
        allDay: Boolean = false,
        title: String = "Reunión",
    ) = PhoneCalendarProposal(
        id = "phr-1",
        title = title,
        start = start,
        end = end,
        allDay = allDay,
        status = status,
        autoAcceptedAt = autoAcceptedAt,
        eventId = eventId,
    )

    @Test
    fun `notification text names the event and its date and time`() {
        assertEquals(
            "Agendé: Reunión · mié 25 nov 13:00–14:00",
            CalendarAutoAccept.notificationText(proposal(), zone),
        )
    }

    @Test
    fun `notification text handles all-day events and a blank title`() {
        assertEquals(
            "Agendé: Feriado · mié 25 nov, todo el día",
            CalendarAutoAccept.notificationText(
                proposal(
                    title = "Feriado",
                    allDay = true,
                    start = "2026-11-25T00:00:00Z",
                    end = "2026-11-26T00:00:00Z",
                ),
                zone,
            ),
        )
        assertEquals(
            "Agendé: Evento · mié 25 nov 13:00–14:00",
            CalendarAutoAccept.notificationText(proposal(title = "  "), zone),
        )
    }

    @Test
    fun `undo is allowed only inside the five minute window`() {
        val accepted = "2026-11-24T12:00:00Z"
        val acceptedMs = java.time.Instant.parse(accepted).toEpochMilli()

        assertTrue(CalendarAutoAccept.canUndo(accepted, acceptedMs))
        assertTrue(CalendarAutoAccept.canUndo(accepted, acceptedMs + 4 * 60_000L))
        assertTrue(CalendarAutoAccept.canUndo(accepted, acceptedMs + CalendarAutoAccept.UNDO_WINDOW_MS))
        assertFalse(
            CalendarAutoAccept.canUndo(
                accepted,
                acceptedMs + CalendarAutoAccept.UNDO_WINDOW_MS + 1,
            )
        )
        assertFalse(CalendarAutoAccept.canUndo(null, acceptedMs))
        assertFalse(CalendarAutoAccept.canUndo("nope", acceptedMs))
        assertFalse(CalendarAutoAccept.canUndo(accepted, acceptedMs - 1))
    }

    @Test
    fun `only an approved and not yet written proposal is eligible`() {
        assertTrue(CalendarAutoAccept.isEligible(proposal()))
        assertFalse(
            CalendarAutoAccept.isEligible(
                proposal(status = PhoneCalendarProposalStatus.PENDING)
            )
        )
        assertFalse(CalendarAutoAccept.isEligible(proposal(autoAcceptedAt = null)))
        assertFalse(CalendarAutoAccept.isEligible(proposal(eventId = "ev-1")))
        assertFalse(
            CalendarAutoAccept.isEligible(
                proposal(start = "nope", end = "nope")
            )
        )
        assertFalse(
            CalendarAutoAccept.isEligible(
                proposal(
                    start = "2026-11-25T14:00:00-03:00",
                    end = "2026-11-25T13:00:00-03:00",
                )
            )
        )
    }

    @Test
    fun `insert values use the same builder as the manual path`() {
        val values = CalendarAutoAccept.buildValues(
            proposal(),
            listOf(calendar),
            lastUsedId = "",
            zone = zone,
        )
        assertNotNull(values)
        assertEquals("1", values?.calendarId)
        assertEquals("Reunión", values?.title)
        assertEquals(
            java.time.Instant.parse("2026-11-25T16:00:00Z").toEpochMilli(),
            values?.startMillis,
        )
        assertEquals(
            java.time.Instant.parse("2026-11-25T17:00:00Z").toEpochMilli(),
            values?.endMillis,
        )

        assertNull(
            CalendarAutoAccept.buildValues(proposal(), emptyList(), lastUsedId = "", zone = zone)
        )
    }
}
