package com.idupi.app.data.phone.approval

import com.idupi.app.domain.model.InboxInteraction
import com.idupi.app.domain.model.InboxInteractionStatus
import com.idupi.app.domain.model.InboxItem

/** What [AlertInteractionTurns] does with one interaction's turn id. */
enum class AlertTurnAction { REGISTER, REMOVE, IGNORE }

/**
 * Process-level bridge between an alert interaction and the local owner-turn
 * proof (alert actions T1/T2).
 *
 * The server runs an alert instruction as a phone-agent turn and includes its
 * id in the interaction (`interaction.turnId`). The app registers that exact
 * turn in [OwnerTurnRegistry] as soon as the POST response names it — before
 * the agent's first command — and removes it when the interaction reaches
 * done/failed or when the registry entry expires. This does not depend on the
 * Alertas screen: the notification listener's inbox poll and the Alertas list
 * both feed [observe], and a turn the phone did not start is ignored.
 */
object AlertInteractionTurns {

    /** Server phone turns time out at 10 min; the local proof lives a little longer. */
    private const val TURN_TTL_MS = 15 * 60_000L
    private const val MAX_TRACKED = 100

    /** Turn ids whose interaction POST was answered on this phone. Bounded. */
    private val startedHere = LinkedHashSet<String>()

    /** Item ids whose interaction the owner started here (covers a lost POST reply). */
    private val startedItems = LinkedHashSet<String>()

    /** Turn ids whose finished answer was already presented (bubble or notification). */
    private val presentedTurns = LinkedHashSet<String>()
    private val lock = Any()

    /** Pure decision: a running turn registers, a terminal one removes, everything else ignores. */
    fun actionFor(status: String, startedHere: Boolean): AlertTurnAction {
        if (!startedHere) return AlertTurnAction.IGNORE
        return when (status) {
            InboxInteractionStatus.RUNNING -> AlertTurnAction.REGISTER
            InboxInteractionStatus.DONE,
            InboxInteractionStatus.FAILED,
            -> AlertTurnAction.REMOVE
            else -> AlertTurnAction.IGNORE
        }
    }

    /**
     * The interaction POST answered with [turnId]: the owner started this
     * interaction from this phone. Register it immediately with a TTL.
     */
    fun started(turnId: String?, nowMillis: Long = System.currentTimeMillis()) {
        val id = turnId?.trim().orEmpty()
        if (id.isEmpty()) return
        track(id)
        OwnerTurnRegistry.register(id, nowMillis + TURN_TTL_MS)
    }

    /**
     * The owner sent an interaction POST for [itemId] from this phone. Kept
     * before the response so a lost reply can still register the turn when the
     * next item poll shows it.
     */
    fun starting(itemId: String) {
        val id = itemId.trim()
        if (id.isEmpty()) return
        synchronized(lock) {
            startedItems.add(id)
            while (startedItems.size > MAX_TRACKED) {
                startedItems.remove(startedItems.first())
            }
        }
    }

    /** The POST answered with a PC investigation (no phone turn): stop looking. */
    fun notStarted(itemId: String) {
        val id = itemId.trim()
        if (id.isEmpty()) return
        synchronized(lock) { startedItems.remove(id) }
    }

    /** Feeds one polled/known item; [InboxItem.interaction] carries the turn id. */
    fun observe(item: InboxItem, nowMillis: Long = System.currentTimeMillis()) {
        val interaction = item.interaction ?: return
        val turnId = interaction.turnId?.trim().orEmpty()
        if (turnId.isEmpty()) return
        val startedHere = synchronized(lock) {
            turnId in this.startedHere || item.id in startedItems
        }
        when (actionFor(interaction.status, startedHere)) {
            AlertTurnAction.REGISTER -> {
                track(turnId)
                OwnerTurnRegistry.register(turnId, nowMillis + TURN_TTL_MS)
            }
            AlertTurnAction.REMOVE -> {
                synchronized(lock) {
                    this.startedHere.remove(turnId)
                    startedItems.remove(item.id)
                }
                OwnerTurnRegistry.remove(turnId)
                presentOnce(item, interaction, turnId)
            }
            AlertTurnAction.IGNORE -> Unit
        }
    }

    /**
     * The finished interaction is shown once: in the bubble when the overlay
     * accepts it, otherwise as a notification. A repeated poll of the same
     * terminal item never presents twice.
     */
    private fun presentOnce(item: InboxItem, interaction: InboxInteraction, turnId: String) {
        val first = synchronized(lock) {
            presentedTurns.add(turnId).also {
                while (presentedTurns.size > MAX_TRACKED) {
                    presentedTurns.remove(presentedTurns.first())
                }
            }
        }
        if (first) AlertAnswerHost.present(item, interaction)
    }

    fun observe(interaction: InboxInteraction?, nowMillis: Long = System.currentTimeMillis()) {
        val activeInteraction = interaction ?: return
        val turnId = activeInteraction.turnId?.trim().orEmpty()
        if (turnId.isEmpty()) return
        val tracked = synchronized(lock) { turnId in startedHere }
        when (actionFor(activeInteraction.status, tracked)) {
            AlertTurnAction.REGISTER -> {
                track(turnId)
                OwnerTurnRegistry.register(turnId, nowMillis + TURN_TTL_MS)
            }
            AlertTurnAction.REMOVE -> {
                synchronized(lock) { startedHere.remove(turnId) }
                OwnerTurnRegistry.remove(turnId)
            }
            AlertTurnAction.IGNORE -> Unit
        }
    }

    private fun track(turnId: String) {
        synchronized(lock) {
            startedHere.add(turnId)
            while (startedHere.size > MAX_TRACKED) {
                startedHere.remove(startedHere.first())
            }
        }
    }

    /** Tests only. */
    fun clear() {
        synchronized(lock) {
            startedHere.clear()
            startedItems.clear()
            presentedTurns.clear()
        }
    }
}
