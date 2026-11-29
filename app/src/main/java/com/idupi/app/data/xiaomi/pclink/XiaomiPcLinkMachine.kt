package com.idupi.app.data.xiaomi.pclink

import java.util.Locale

/** Server state of a PC-assisted link, as far as the phone acts on it. */
enum class XiaomiPcLinkPhase {
    WAITING,
    SCANNING,
    READY,
    CLAIMED,
    FAILED,
    EXPIRED,
    ;

    companion object {
        fun fromWire(state: String): XiaomiPcLinkPhase? = when (state.trim().lowercase(Locale.ROOT)) {
            "waiting" -> WAITING
            "scanning" -> SCANNING
            "ready" -> READY
            "claimed" -> CLAIMED
            "failed" -> FAILED
            "expired" -> EXPIRED
            else -> null
        }
    }
}

/**
 * What Ajustes > Cuentas > Xiaomi shows for one PC-assisted link (T9).
 *
 * [loginUrl] is kept in memory only and is never logged: its query string is
 * the long-poll credential the PC is waiting on. [openLoginRequested] is set
 * once when the owner starts the link, so the screen opens the phone's browser
 * exactly once; a link the agent started is only resumed, never auto-opened.
 */
data class XiaomiPcLinkUi(
    val linkId: String,
    val loginUrl: String,
    val phase: XiaomiPcLinkPhase = XiaomiPcLinkPhase.WAITING,
    val regionsDone: Int = 0,
    val regionsTotal: Int = XiaomiPcLinkMachine.SCAN_REGIONS,
    val deviceCount: Int = 0,
    val message: String? = null,
    val resumed: Boolean = false,
    val openLoginRequested: Boolean = false,
) {

    val terminal: Boolean
        get() = phase == XiaomiPcLinkPhase.CLAIMED ||
            phase == XiaomiPcLinkPhase.FAILED ||
            phase == XiaomiPcLinkPhase.EXPIRED

    val active: Boolean get() = !terminal

    /** The link is still waiting for the owner, so its browser page can help. */
    val canOpenLogin: Boolean
        get() = phase == XiaomiPcLinkPhase.WAITING || phase == XiaomiPcLinkPhase.SCANNING

    /** Ready means the PC finished the scan and the one-shot claim is due. */
    val isClaimable: Boolean get() = phase == XiaomiPcLinkPhase.READY

    /** Short state badge in Spanish; the long sentence is [statusLine]. */
    fun statusLabel(): String = when (phase) {
        XiaomiPcLinkPhase.WAITING -> "Esperando"
        XiaomiPcLinkPhase.SCANNING -> "Buscando"
        XiaomiPcLinkPhase.READY -> "Listo"
        XiaomiPcLinkPhase.CLAIMED -> "Listo"
        XiaomiPcLinkPhase.FAILED -> "Sin completar"
        XiaomiPcLinkPhase.EXPIRED -> "Vencido"
    }

    /** The one line under the card title: state plus counts, never a URL. */
    fun statusLine(): String = when (phase) {
        XiaomiPcLinkPhase.WAITING -> XiaomiPcLinkMachine.WAITING_TEXT
        XiaomiPcLinkPhase.SCANNING -> {
            val total = regionsTotal.takeIf { it > 0 } ?: XiaomiPcLinkMachine.SCAN_REGIONS
            val done = regionsDone.coerceIn(0, total)
            "Buscando equipos en $done/$total regiones…"
        }
        XiaomiPcLinkPhase.READY,
        XiaomiPcLinkPhase.CLAIMED,
        -> message ?: deviceLine(deviceCount)
        XiaomiPcLinkPhase.FAILED -> message ?: XiaomiPcLinkMachine.FAILED_TEXT
        XiaomiPcLinkPhase.EXPIRED -> message ?: XiaomiPcLinkMachine.EXPIRED_TEXT
    }

    override fun toString(): String =
        "XiaomiPcLinkUi(linkId=$linkId, phase=$phase, regions=$regionsDone/$regionsTotal, " +
            "devices=$deviceCount, resumed=$resumed)"

    private fun deviceLine(count: Int): String = when (count) {
        0 -> "Listo: sin equipos."
        1 -> "Listo: 1 equipo."
        else -> "Listo: $count equipos."
    }
}

/**
 * Transitions of one PC-assisted link. The ViewModel does I/O only and applies
 * the events here, so start -> waiting -> scanning -> ready -> claim and the
 * failed/expired/410 paths are JVM-tested without Android.
 *
 * Terminal phases are sticky: a late poll can never resurrect a claimed or
 * expired link, which is how a second claim is ruled out even if the server
 * keeps answering `ready` while the claim is in flight.
 */
object XiaomiPcLinkMachine {

    const val SCAN_REGIONS = 8
    const val WAITING_TEXT = "Esperando el inicio de sesión…"
    const val EXPIRED_TEXT = "El enlace venció. Empieza de nuevo."
    const val GONE_TEXT = "Ese enlace ya se usó o venció. Empieza de nuevo."
    const val ALREADY_CLAIMED_TEXT = "Ese enlace ya se usó en otro teléfono."
    const val FAILED_TEXT = "No se pudo completar la vinculación."
    const val UNKNOWN_STATE_TEXT = "La PC devolvió un estado desconocido."

    fun started(link: XiaomiPcLinkStart, resumed: Boolean): XiaomiPcLinkUi = XiaomiPcLinkUi(
        linkId = link.linkId,
        loginUrl = link.loginUrl,
        phase = XiaomiPcLinkPhase.WAITING,
        regionsTotal = SCAN_REGIONS,
        resumed = resumed,
        // The browser opens once for a link this phone started. A resumed,
        // agent-started link waits for the "Abrir inicio de sesión" button.
        openLoginRequested = !resumed,
    )

    fun applyStatus(current: XiaomiPcLinkUi, status: XiaomiPcLinkStatus): XiaomiPcLinkUi {
        if (current.terminal) return current
        val phase = XiaomiPcLinkPhase.fromWire(status.state)
            ?: return current.copy(
                phase = XiaomiPcLinkPhase.FAILED,
                message = UNKNOWN_STATE_TEXT,
                openLoginRequested = false,
            )
        return when (phase) {
            XiaomiPcLinkPhase.WAITING -> current.copy(
                phase = XiaomiPcLinkPhase.WAITING,
                openLoginRequested = false,
            )
            XiaomiPcLinkPhase.SCANNING -> {
                val total = status.regionsTotal.takeIf { it > 0 }
                    ?: current.regionsTotal.takeIf { it > 0 }
                    ?: SCAN_REGIONS
                current.copy(
                    phase = XiaomiPcLinkPhase.SCANNING,
                    regionsDone = status.regionsDone.coerceIn(0, total),
                    regionsTotal = total,
                    deviceCount = status.deviceCount.coerceAtLeast(0),
                    message = null,
                    openLoginRequested = false,
                )
            }
            XiaomiPcLinkPhase.READY -> {
                val total = status.regionsTotal.takeIf { it > 0 }
                    ?: current.regionsTotal.takeIf { it > 0 }
                    ?: SCAN_REGIONS
                current.copy(
                    phase = XiaomiPcLinkPhase.READY,
                    regionsDone = status.regionsDone.coerceIn(0, total),
                    regionsTotal = total,
                    deviceCount = status.deviceCount.coerceAtLeast(0),
                    message = null,
                    openLoginRequested = false,
                )
            }
            XiaomiPcLinkPhase.CLAIMED -> current.copy(
                phase = XiaomiPcLinkPhase.CLAIMED,
                deviceCount = status.deviceCount.coerceAtLeast(0),
                message = ALREADY_CLAIMED_TEXT,
                openLoginRequested = false,
            )
            XiaomiPcLinkPhase.FAILED -> current.copy(
                phase = XiaomiPcLinkPhase.FAILED,
                message = status.error?.takeIf { it.isNotBlank() } ?: FAILED_TEXT,
                openLoginRequested = false,
            )
            XiaomiPcLinkPhase.EXPIRED -> current.copy(
                phase = XiaomiPcLinkPhase.EXPIRED,
                message = EXPIRED_TEXT,
                openLoginRequested = false,
            )
        }
    }

    /** The one claim succeeded: the server already wiped the link's devices. */
    fun claimed(current: XiaomiPcLinkUi, claim: XiaomiPcLinkClaim): XiaomiPcLinkUi =
        current.copy(
            phase = XiaomiPcLinkPhase.CLAIMED,
            deviceCount = claim.devices.size,
            message = null,
            openLoginRequested = false,
        )

    /** A 404/410 while polling or claiming: the link no longer exists. */
    fun gone(current: XiaomiPcLinkUi): XiaomiPcLinkUi = current.copy(
        phase = XiaomiPcLinkPhase.EXPIRED,
        message = GONE_TEXT,
        openLoginRequested = false,
    )

    fun failed(current: XiaomiPcLinkUi, message: String? = null): XiaomiPcLinkUi = current.copy(
        phase = XiaomiPcLinkPhase.FAILED,
        message = message?.takeIf { it.isNotBlank() } ?: FAILED_TEXT,
        openLoginRequested = false,
    )

    /** "Cerrar" drops the card; there is no link to keep. */
    fun closed(): XiaomiPcLinkUi? = null
}
