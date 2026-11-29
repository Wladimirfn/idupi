package com.idupi.app.data.phone.approval

/**
 * Turns started ON THIS PHONE that are still queued or running.
 *
 * The server marks an owner-turn approval as approved on its own, so the wire
 * alone cannot prove the owner asked for that step from this device. The bubble
 * controller and the alert-interaction host register a turn id as soon as the
 * app knows it and remove it on any terminal status or when a new turn
 * supersedes it. [ApprovalGate] accepts an owner-request approval only while
 * its turn is in this registry; anything else stays
 * `APPROVAL_NOT_GRANTED_ON_PHONE`.
 *
 * An entry may carry an expiry (alert interactions do): a turn the phone never
 * saw reach a terminal status stops authorizing commands after it. Bubble turns
 * register without an expiry and are removed explicitly.
 *
 * Process-wide and thread-safe: the accessibility executor (the gate) and the
 * UI/notification layers run on different threads inside the same app process.
 */
object OwnerTurnRegistry {

    /** turn id -> expiry in epoch millis (null = no expiry). */
    private val active = mutableMapOf<String, Long?>()

    /** Owner-request approvals already turned into a local grant. Bounded. */
    private val issuedApprovals = ArrayDeque<String>()

    /** Remembers [turnId], optionally until [expiresAtMillis]. Blank ids are ignored. */
    @Synchronized
    fun register(turnId: String, expiresAtMillis: Long? = null) {
        val id = turnId.trim()
        if (id.isEmpty()) return
        active[id] = expiresAtMillis
    }

    /** Forgets [turnId]. A no-op when it was never active. */
    @Synchronized
    fun remove(turnId: String) {
        active.remove(turnId.trim())
    }

    /** True while the turn that started [turnId] still owns it on this phone. */
    @Synchronized
    fun isActive(turnId: String, nowMillis: Long = System.currentTimeMillis()): Boolean {
        pruneExpired(nowMillis)
        val id = turnId.trim()
        return id.isNotEmpty() && id in active
    }

    /**
     * True while any turn started on this phone is queued or running (T23).
     * The voice approval of an outbound message only applies inside such a
     * turn; with none active the approval keeps its notification.
     */
    @Synchronized
    fun hasActiveTurn(nowMillis: Long = System.currentTimeMillis()): Boolean {
        pruneExpired(nowMillis)
        return active.isNotEmpty()
    }

    private fun pruneExpired(nowMillis: Long) {
        active.entries.removeAll { (_, expiresAt) ->
            expiresAt != null && expiresAt <= nowMillis
        }
    }

    /**
     * Claims [approvalId] for materialization and returns true exactly once, so
     * a replayed command cannot mint a second grant from the same approval. The
     * gate records a one-use ledger grant right after a successful claim.
     */
    @Synchronized
    fun claimOwnerApproval(approvalId: String): Boolean {
        val id = approvalId.trim()
        if (id.isEmpty()) return false
        if (id in issuedApprovals) return false
        issuedApprovals.addLast(id)
        while (issuedApprovals.size > MAX_ISSUED_APPROVALS) issuedApprovals.removeFirst()
        return true
    }

    /** Drops every id. Only tests need it. */
    @Synchronized
    fun clear() {
        active.clear()
        issuedApprovals.clear()
    }

    private const val MAX_ISSUED_APPROVALS = 100
}
