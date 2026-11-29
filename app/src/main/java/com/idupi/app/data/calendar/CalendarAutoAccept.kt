package com.idupi.app.data.calendar

import com.idupi.app.domain.model.PhoneCalendarProposal
import com.idupi.app.domain.model.PhoneCalendarProposalStatus
import com.idupi.app.domain.model.PhoneCalendarRef
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.Locale

/**
 * Pure pieces of Agenda auto mode (polish-round T4).
 *
 * The PC accepts a safe proposal by itself and marks it `approved` with
 * `autoAcceptedAt`; the phone still owns the calendar write. This object decides
 * which proposals the phone must write, builds the exact insert values with the
 * same code the manual flow uses, formats the "Agendé" notice, and enforces the
 * five-minute undo window.
 */
object CalendarAutoAccept {

    /** The notice offers "Deshacer" for this long. */
    const val UNDO_WINDOW_MS = 5 * 60 * 1000L

    /**
     * A proposal the phone must write: auto-accepted, not written yet, with a
     * usable start and end. Manual approvals never carry `autoAcceptedAt`.
     */
    fun isEligible(proposal: PhoneCalendarProposal): Boolean {
        if (proposal.status != PhoneCalendarProposalStatus.APPROVED) return false
        if (proposal.autoAcceptedAt.isNullOrBlank()) return false
        if (!proposal.eventId.isNullOrBlank()) return false
        val start = CalendarOverlap.parseInstant(proposal.start) ?: return false
        val end = CalendarOverlap.parseInstant(proposal.end) ?: return false
        return end > start
    }

    /** True while the owner may still undo the automatic insert. */
    fun canUndo(autoAcceptedAt: String?, nowMillis: Long): Boolean {
        val accepted = CalendarOverlap.parseInstant(autoAcceptedAt) ?: return false
        val elapsed = nowMillis - accepted
        return elapsed in 0..UNDO_WINDOW_MS
    }

    /**
     * Insert values for an auto-accepted proposal, using the same builder as
     * the manual "Guardar" path. Null means no writable calendar or an invalid
     * draft; the next poll retries.
     */
    fun buildValues(
        proposal: PhoneCalendarProposal,
        calendars: List<PhoneCalendarRef>,
        lastUsedId: String?,
        zone: ZoneId,
    ): CalendarInsertValues? {
        val draft = CalendarEventBuilder.toDraft(
            prefill = CalendarEventBuilder.prefillFor(proposal),
            calendars = calendars,
            lastUsedId = lastUsedId,
            zone = zone,
        )
        return (CalendarEventBuilder.build(draft, calendars, zone) as? CalendarDraftResult.Valid)
            ?.values
    }

    /** "Agendé: <título> · <fecha hora>" for the post-accept notification. */
    fun notificationText(proposal: PhoneCalendarProposal, zone: ZoneId): String {
        val title = proposal.title.trim().ifBlank { "Evento" }
        val whenText = whenLabel(proposal, zone)
        return if (whenText.isBlank()) "Agendé: $title" else "Agendé: $title · $whenText"
    }

    /** "lun 25 nov 13:00–14:00" / "lun 25 nov, todo el día". */
    fun whenLabel(proposal: PhoneCalendarProposal, zone: ZoneId): String {
        val startMillis = CalendarOverlap.parseInstant(proposal.start) ?: return ""
        val date = if (proposal.allDay) {
            Instant.ofEpochMilli(startMillis).atZone(ZoneOffset.UTC).toLocalDate()
        } else {
            Instant.ofEpochMilli(startMillis).atZone(zone).toLocalDate()
        }
        val day = "${weekdayLabel(date.dayOfWeek.value)} ${date.dayOfMonth} " +
            monthLabel(date.monthValue)
        if (proposal.allDay) return "$day, todo el día"
        val start = clockLabel(proposal.start, zone) ?: return day
        val end = clockLabel(proposal.end, zone) ?: start
        return "$day $start–$end"
    }

    private fun clockLabel(iso: String, zone: ZoneId): String? {
        val ms = CalendarOverlap.parseInstant(iso) ?: return null
        val time = Instant.ofEpochMilli(ms).atZone(zone)
        return String.format(Locale.US, "%02d:%02d", time.hour, time.minute)
    }

    private val WEEKDAYS = arrayOf("lun", "mar", "mié", "jue", "vie", "sáb", "dom")
    private val MONTHS = arrayOf(
        "ene", "feb", "mar", "abr", "may", "jun",
        "jul", "ago", "sep", "oct", "nov", "dic",
    )

    private fun weekdayLabel(isoDay: Int): String = WEEKDAYS[(isoDay - 1).coerceIn(0, 6)]

    private fun monthLabel(isoMonth: Int): String = MONTHS[(isoMonth - 1).coerceIn(0, 11)]
}
