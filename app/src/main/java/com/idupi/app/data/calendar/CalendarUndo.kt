package com.idupi.app.data.calendar

import kotlinx.coroutines.CancellationException

/**
 * Owner undo of an auto-accepted proposal (polish-round T4), made durable.
 *
 * The local delete is the owner-visible result and always happens first. The
 * reject that tells the PC is best-effort: a failed or unavailable reject
 * leaves an `undone` marker so a restarted process retries it instead of
 * inserting the event again.
 */
object CalendarUndo {

    /**
     * Deletes the local event (when there is one) and reports the rejection.
     *
     * @return true when the reject reached the PC.
     */
    suspend fun run(
        proposalId: String,
        eventId: String?,
        markers: CalendarAutoAcceptMarkerStore,
        deleteEvent: (String) -> Unit,
        reject: (suspend () -> Boolean)?,
    ): Boolean {
        if (proposalId.isBlank()) return false
        val marker = markers.marker(proposalId)
        val eventToDelete = eventId?.takeIf { it.isNotBlank() }
            ?: marker?.eventId?.takeIf { it.isNotBlank() }
        if (eventToDelete != null) {
            runCatching { deleteEvent(eventToDelete) }
        }
        val rejected = reject != null && try {
            reject()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (rejected) {
            markers.remove(proposalId)
        } else {
            markers.put(
                proposalId,
                CalendarAutoAcceptMarker(
                    eventId = eventToDelete.orEmpty(),
                    state = CalendarAutoAcceptMarkerState.UNDONE,
                ),
            )
        }
        return rejected
    }
}
