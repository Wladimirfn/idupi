package com.idupi.app.data.inbox

/** Transport outcome. It does not decide whether Android keeps the original. */
enum class InboxUploadOutcome { ACCEPTED, QUEUED, DISCARDED }

/** What the listener does with the original notification after capture. */
enum class InboxShadeAction { CANCEL, KEEP }

/**
 * Everything the shade decision needs, as plain values (B1). The listener
 * fills it from the parsed capture and the notification snapshot, so the whole
 * matrix is JVM-testable.
 */
data class InboxShadeCandidate(
    /** A durable local copy exists (and the retry queue staged it). */
    val saved: Boolean,
    /** The capture did not pass the owner's filter (silence rule, promotion, digest-only). */
    val filtered: Boolean,
    /** Owner switch: remove every captured notification from the shade. */
    val clearCaptured: Boolean,
    /** Owner switch: "Ocultar de la barra lo que IDUPI filtra". */
    val hideFiltered: Boolean,
    /** VIP app/person: never touch its notifications. */
    val vip: Boolean = false,
    val isOwnPackage: Boolean = false,
    val isOngoing: Boolean = false,
    val isForegroundService: Boolean = false,
    val category: String? = null,
    /** Verification codes must stay visible even when they arrive in mail. */
    val looksLikeSecurityCode: Boolean = false,
)

/**
 * Removes filtered notifications from the Android shade after IDUPI captured
 * them (B1).
 *
 * The old rule required an active bubble (accessibility overlay) before it
 * would cancel anything, so on a phone without that grant every notification
 * stayed in the shade even though IDUPI had a durable copy. The durable copy
 * is now the only prerequisite. `filtered` follows the new switch; everything
 * else follows the existing "clear captured" switch.
 *
 * The never-cancel list is absolute: ongoing/foreground-service
 * notifications, calls, alarms, navigation, media, system/security categories,
 * IDUPI's own notifications, verification codes and VIP sources keep their
 * system notification no matter what the filter says.
 */
object InboxShadePolicy {

    /** Categories the system owns; cancelling them hides a live state. */
    private val PROTECTED_CATEGORIES = setOf(
        "call",
        "alarm",
        "navigation",
        "media",
        "transport",
        "service",
        "system",
        "event",
    )

    private val CODE_WORD = Regex(
        "\\b(código|codigo|code|otp|pin|token|clave|contraseña|contrasena|password|" +
            "verificación|verificacion|verification)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val CODE_DIGITS = Regex("\\b\\d{4,8}\\b")

    fun decide(candidate: InboxShadeCandidate): InboxShadeAction {
        if (!candidate.saved) return InboxShadeAction.KEEP
        if (candidate.isOwnPackage || candidate.vip) return InboxShadeAction.KEEP
        if (candidate.isOngoing || candidate.isForegroundService) return InboxShadeAction.KEEP
        if (candidate.category?.trim()?.lowercase()?.let { it in PROTECTED_CATEGORIES } == true) {
            return InboxShadeAction.KEEP
        }
        if (candidate.looksLikeSecurityCode) return InboxShadeAction.KEEP
        val remove = if (candidate.filtered) candidate.hideFiltered else candidate.clearCaptured
        return if (remove) InboxShadeAction.CANCEL else InboxShadeAction.KEEP
    }

    fun shouldCancel(candidate: InboxShadeCandidate): Boolean =
        decide(candidate) == InboxShadeAction.CANCEL

    /**
     * Compatibility shape used by older call sites and tests: a saved capture
     * leaves the shade when it is silenced or when the owner clears captured
     * notifications. There is no bubble prerequisite.
     */
    fun shouldCancel(
        saved: Boolean,
        bubbleCanShow: Boolean,
        clearCaptured: Boolean,
        silenced: Boolean = false,
    ): Boolean = shouldCancel(
        InboxShadeCandidate(
            saved = saved,
            filtered = silenced,
            clearCaptured = clearCaptured,
            hideFiltered = true,
        ),
    )

    /** OTP / verification code detection for notifications that would otherwise be cancelled. */
    fun looksLikeSecurityCode(vararg text: String?): Boolean {
        val joined = text.filterNotNull().joinToString(" ")
        if (joined.isBlank()) return false
        return CODE_WORD.containsMatchIn(joined) && CODE_DIGITS.containsMatchIn(joined)
    }
}
