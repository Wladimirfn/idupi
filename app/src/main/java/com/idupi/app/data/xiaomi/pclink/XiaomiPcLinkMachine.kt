package com.idupi.app.data.xiaomi.pclink

import java.util.Locale

/** Server state of a PC-assisted link, as far as the phone acts on it. */
enum class XiaomiPcLinkPhase {
    WAITING,
    NEEDS_CREDENTIALS,
    NEEDS_CODE,
    NEEDS_CAPTCHA,
    SCANNING,
    READY,
    CLAIMED,
    FAILED,
    EXPIRED,
    ;

    companion object {
        fun fromWire(state: String): XiaomiPcLinkPhase? = when (state.trim().lowercase(Locale.ROOT)) {
            "waiting" -> WAITING
            "needs_credentials" -> NEEDS_CREDENTIALS
            "needs_code" -> NEEDS_CODE
            "needs_captcha" -> NEEDS_CAPTCHA
            "scanning" -> SCANNING
            "ready" -> READY
            "claimed" -> CLAIMED
            "failed" -> FAILED
            "expired" -> EXPIRED
            else -> null
        }

        /** A diagnostic name: only a known phase is printed, never the raw state. */
        fun logName(state: String): String =
            fromWire(state)?.name?.lowercase(Locale.ROOT) ?: "unknown"
    }
}

/**
 * What Ajustes > Cuentas > Xiaomi shows for one PC-assisted link (T9).
 *
 * [loginUrl] is kept in memory only and is never logged: its query string is
 * the long-poll credential the PC is waiting on. [openLoginRequested] is set
 * only for a QR start, so the screen opens the phone's browser exactly once; a
 * password start (the primary route) asks for credentials here instead. A link
 * the agent started is only resumed, never auto-opened.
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
    /** QR starts can finish in a browser; the password route cannot. */
    val browserLogin: Boolean = true,
    /** Base64 captcha for [XiaomiPcLinkPhase.NEEDS_CAPTCHA]; never persisted. */
    val captchaImage: String? = null,
) {

    val terminal: Boolean
        get() = phase == XiaomiPcLinkPhase.CLAIMED ||
            phase == XiaomiPcLinkPhase.FAILED ||
            phase == XiaomiPcLinkPhase.EXPIRED

    val active: Boolean get() = !terminal

    /** The link is still waiting for the owner, so its browser page can help. */
    val canOpenLogin: Boolean
        get() = browserLogin &&
            (phase == XiaomiPcLinkPhase.WAITING || phase == XiaomiPcLinkPhase.SCANNING)

    /** Ready means the PC finished the scan and the one-shot claim is due. */
    val isClaimable: Boolean get() = phase == XiaomiPcLinkPhase.READY

    val needsCredentials: Boolean get() = phase == XiaomiPcLinkPhase.NEEDS_CREDENTIALS
    val needsCode: Boolean get() = phase == XiaomiPcLinkPhase.NEEDS_CODE
    val needsCaptcha: Boolean get() = phase == XiaomiPcLinkPhase.NEEDS_CAPTCHA

    fun captchaBytes(): ByteArray? = XiaomiPcLinkCaptcha.decode(captchaImage)

    /** Short state badge in Spanish; the long sentence is [statusLine]. */
    fun statusLabel(): String = when (phase) {
        XiaomiPcLinkPhase.WAITING -> "Esperando"
        XiaomiPcLinkPhase.NEEDS_CREDENTIALS -> "Tu cuenta"
        XiaomiPcLinkPhase.NEEDS_CODE -> "Código"
        XiaomiPcLinkPhase.NEEDS_CAPTCHA -> "Captcha"
        XiaomiPcLinkPhase.SCANNING -> "Buscando"
        XiaomiPcLinkPhase.READY -> "Listo"
        XiaomiPcLinkPhase.CLAIMED -> "Listo"
        XiaomiPcLinkPhase.FAILED -> "Sin completar"
        XiaomiPcLinkPhase.EXPIRED -> "Vencido"
    }

    /** The one line under the card title: state plus counts, never a URL. */
    fun statusLine(): String = when (phase) {
        XiaomiPcLinkPhase.WAITING -> XiaomiPcLinkMachine.WAITING_TEXT
        XiaomiPcLinkPhase.NEEDS_CREDENTIALS -> XiaomiPcLinkMachine.CREDENTIALS_TEXT
        XiaomiPcLinkPhase.NEEDS_CODE -> XiaomiPcLinkMachine.CODE_TEXT
        XiaomiPcLinkPhase.NEEDS_CAPTCHA -> XiaomiPcLinkMachine.CAPTCHA_TEXT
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
    const val CREDENTIALS_TEXT =
        "Escribe tu usuario y clave de Xiaomi para que la PC inicie sesión."
    const val CODE_TEXT = "Escribe el código que Xiaomi envió a tu correo."
    const val CAPTCHA_TEXT = "Escribe el código de la imagen del captcha."
    const val EXPIRED_TEXT = "El enlace venció. Empieza de nuevo."
    const val GONE_TEXT = "Ese enlace ya se usó o venció. Empieza de nuevo."
    const val ALREADY_CLAIMED_TEXT = "Ese enlace ya se usó en otro teléfono."
    const val FAILED_TEXT = "No se pudo completar la vinculación."
    const val UNKNOWN_STATE_TEXT = "La PC devolvió un estado desconocido."

    fun started(
        link: XiaomiPcLinkStart,
        resumed: Boolean,
        openLogin: Boolean = false,
    ): XiaomiPcLinkUi = XiaomiPcLinkUi(
        linkId = link.linkId,
        loginUrl = link.loginUrl,
        phase = XiaomiPcLinkPhase.WAITING,
        regionsTotal = SCAN_REGIONS,
        resumed = resumed,
        // A QR start opens the phone's browser once; the password route (the
        // primary one) asks for credentials in the app instead. A resumed link
        // keeps the button as the way to finish a QR session it did not start.
        openLoginRequested = openLogin,
        browserLogin = openLogin || resumed,
    )

    fun applyStatus(current: XiaomiPcLinkUi, status: XiaomiPcLinkStatus): XiaomiPcLinkUi {
        if (current.terminal) return current
        val phase = XiaomiPcLinkPhase.fromWire(status.state)
            ?: return current.copy(
                phase = XiaomiPcLinkPhase.FAILED,
                message = UNKNOWN_STATE_TEXT,
                openLoginRequested = false,
                captchaImage = null,
            )
        return when (phase) {
            XiaomiPcLinkPhase.WAITING -> current.copy(
                phase = XiaomiPcLinkPhase.WAITING,
                openLoginRequested = false,
                captchaImage = null,
            )
            XiaomiPcLinkPhase.NEEDS_CREDENTIALS -> current.copy(
                phase = XiaomiPcLinkPhase.NEEDS_CREDENTIALS,
                message = null,
                openLoginRequested = false,
                captchaImage = null,
            )
            XiaomiPcLinkPhase.NEEDS_CODE -> current.copy(
                phase = XiaomiPcLinkPhase.NEEDS_CODE,
                message = null,
                openLoginRequested = false,
                captchaImage = null,
            )
            XiaomiPcLinkPhase.NEEDS_CAPTCHA -> current.copy(
                phase = XiaomiPcLinkPhase.NEEDS_CAPTCHA,
                message = null,
                openLoginRequested = false,
                captchaImage = status.captchaImage?.takeIf { it.isNotBlank() },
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
                    captchaImage = null,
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
                    captchaImage = null,
                )
            }
            XiaomiPcLinkPhase.CLAIMED -> current.copy(
                phase = XiaomiPcLinkPhase.CLAIMED,
                deviceCount = status.deviceCount.coerceAtLeast(0),
                message = ALREADY_CLAIMED_TEXT,
                openLoginRequested = false,
                captchaImage = null,
            )
            XiaomiPcLinkPhase.FAILED -> current.copy(
                phase = XiaomiPcLinkPhase.FAILED,
                message = status.error?.takeIf { it.isNotBlank() } ?: FAILED_TEXT,
                openLoginRequested = false,
                captchaImage = null,
            )
            XiaomiPcLinkPhase.EXPIRED -> current.copy(
                phase = XiaomiPcLinkPhase.EXPIRED,
                message = EXPIRED_TEXT,
                openLoginRequested = false,
                captchaImage = null,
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
            captchaImage = null,
        )

    /** A 404/410 while polling or claiming: the link no longer exists. */
    fun gone(current: XiaomiPcLinkUi): XiaomiPcLinkUi = current.copy(
        phase = XiaomiPcLinkPhase.EXPIRED,
        message = GONE_TEXT,
        openLoginRequested = false,
        captchaImage = null,
    )

    fun failed(current: XiaomiPcLinkUi, message: String? = null): XiaomiPcLinkUi = current.copy(
        phase = XiaomiPcLinkPhase.FAILED,
        message = message?.takeIf { it.isNotBlank() } ?: FAILED_TEXT,
        openLoginRequested = false,
        captchaImage = null,
    )

    /**
     * The PC answers a legacy QR-only build: finish the sign-in in the phone's
     * browser instead of failing. This keeps the app usable while the server
     * half adopts the password contract from the task file.
     */
    fun browserFallback(current: XiaomiPcLinkUi): XiaomiPcLinkUi = current.copy(
        browserLogin = true,
        openLoginRequested = true,
        message = null,
    )

    /** "Cerrar" drops the card; there is no link to keep. */
    fun closed(): XiaomiPcLinkUi? = null
}
