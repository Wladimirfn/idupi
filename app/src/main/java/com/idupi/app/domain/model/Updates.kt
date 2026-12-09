package com.idupi.app.domain.model

import kotlinx.serialization.Serializable

/**
 * The PC's cached updates feed (`GET /api/v1/updates`, updates-inbox S2/S9).
 *
 * Everything is read-only on the phone: idu-pi runs detection, notes, previews
 * and installers on the PC, and this app shows the feed and starts server-side
 * jobs. Every field has a default so the server can add fields without
 * breaking old builds (`ignoreUnknownKeys` lives in `RealIduPiClient`).
 *
 * [error] is the last refresh failure: the server keeps the last good feed, so
 * a non-null error means "what you see may be stale", never "the list is gone".
 */
@Serializable
data class UpdatesFeed(
    val items: List<UpdateItem> = emptyList(),
    val tracked: Int = 0,
    val refreshedAt: String? = null,
    val refreshing: Boolean = false,
    val error: UpdatesFeedError? = null,
) {

    /**
     * The inbox rows: something is new (an update) or broken (a launcher that
     * no longer works). S8: "nothing shows when everything is current".
     */
    val inboxItems: List<UpdateItem>
        get() = items.filter { it.contributesToInbox() }

    /** Drawer badge and "appears only when there is something" gate. */
    val inboxCount: Int
        get() = inboxItems.size
}

/** `{code, message}` of the last failed refresh; both nullable on the wire. */
@Serializable
data class UpdatesFeedError(
    val code: String? = null,
    val message: String? = null,
)

/**
 * One tracked item, exactly as idu-pi reports it through the server.
 *
 * [update] is the argv the PC may run, or null when the item is manual (pinned
 * versions, unsupported installers): those rows show [notes] instead of
 * "Aplicar" (S4). [notes] doubles as the broken-launcher reason (S8).
 */
@Serializable
data class UpdateItem(
    val id: String = "",
    val name: String = "",
    val kind: String = "",
    val source: String = "",
    val installed: String? = null,
    val latest: String? = null,
    val updateAvailable: Boolean = false,
    val usedBy: List<String> = emptyList(),
    val update: List<String>? = null,
    val status: String = STATUS_OK,
    val notesUrl: String? = null,
    val notes: List<String> = emptyList(),
) {

    val isBroken: Boolean
        get() = status == STATUS_BROKEN

    /** The server only applies items that carry an update argv. */
    val canApply: Boolean
        get() = updateAvailable && !update.isNullOrEmpty()

    fun contributesToInbox(): Boolean = updateAvailable || isBroken

    companion object {
        const val STATUS_OK = "ok"
        const val STATUS_BROKEN = "broken"
    }
}

/** `GET /api/v1/updates/:id/notes`: cached release notes, newest first. */
@Serializable
data class UpdateNotes(
    val id: String = "",
    val url: String? = null,
    val releases: List<UpdateRelease> = emptyList(),
)

@Serializable
data class UpdateRelease(
    val version: String = "",
    val body: String = "",
)

/**
 * Agent summary of one item (`POST` starts it, `GET` reports it).
 * `none` means it was never requested; only `pending` is worth polling.
 */
@Serializable
data class UpdateSummary(
    val status: String = STATUS_NONE,
    val text: String = "",
    val error: String? = null,
) {
    val isPending: Boolean get() = status == STATUS_PENDING
    val isReady: Boolean get() = status == STATUS_READY
    val isFailed: Boolean get() = status == STATUS_FAILED

    companion object {
        const val STATUS_NONE = "none"
        const val STATUS_PENDING = "pending"
        const val STATUS_READY = "ready"
        const val STATUS_FAILED = "failed"
    }
}

/** `POST /api/v1/updates/apply` answers 202 with the new job's id. */
@Serializable
data class UpdateApplyAccepted(
    val jobId: String = "",
)

/**
 * One server-side apply job (`GET /api/v1/updates/jobs/:jobId`).
 *
 * The job is the only place an installer runs (S4): it previews first, applies
 * only `compatible` items, and parks `review`/`unchecked` items in
 * [STATUS_AWAITING_CONFIRMATION] until the owner confirms them.
 */
@Serializable
data class UpdateJob(
    val id: String = "",
    val origin: String = "",
    val status: String = "",
    val items: List<UpdateJobItem> = emptyList(),
    val createdAt: String? = null,
    val startedAt: String? = null,
    val finishedAt: String? = null,
) {
    val isRunning: Boolean get() = status == STATUS_RUNNING
    val isAwaitingConfirmation: Boolean get() = status == STATUS_AWAITING_CONFIRMATION
    val isFinished: Boolean get() = status == STATUS_DONE

    /** Ids the owner still has to confirm before they are applied. */
    fun awaitingConfirmationIds(): List<String> =
        items.filter { it.status == UpdateJobItem.STATUS_AWAITING_CONFIRMATION }
            .map { it.id }
            .filter { it.isNotBlank() }

    companion object {
        const val STATUS_RUNNING = "running"
        const val STATUS_AWAITING_CONFIRMATION = "awaiting_confirmation"
        const val STATUS_DONE = "done"
    }
}

/**
 * One item inside a job. [verdict] is idu-pi's preview result
 * (`compatible|review|unchecked`); [code] + [note] carry the failure or the
 * preview reason, and [outputTail] keeps at most the last ~2000 chars.
 */
@Serializable
data class UpdateJobItem(
    val id: String = "",
    val name: String = "",
    val from: String? = null,
    val to: String? = null,
    val verdict: String? = null,
    val status: String = "",
    val code: String? = null,
    val note: String? = null,
    val outputTail: String? = null,
) {
    companion object {
        const val STATUS_QUEUED = "queued"
        const val STATUS_PREVIEWING = "previewing"
        const val STATUS_APPLYING = "applying"
        const val STATUS_APPLIED = "applied"
        const val STATUS_FAILED = "failed"
        const val STATUS_MANUAL = "manual"
        const val STATUS_AWAITING_CONFIRMATION = "awaiting_confirmation"
        const val STATUS_SKIPPED = "skipped"
    }
}

/** `GET|PUT /api/v1/updates/settings`: auto-update for compatible items (S5). */
@Serializable
data class UpdatesSettings(
    val autoUpdate: Boolean = false,
)
