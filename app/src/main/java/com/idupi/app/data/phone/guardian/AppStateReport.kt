package com.idupi.app.data.phone.guardian

/**
 * Parser for the helper's `app-state` text (phone-guardian T2 follow-up):
 * `runAnyInBackground<TAB><mode>` then `standby<TAB><bucket>`.
 *
 * `unknown` or a missing line means the helper could not read that dimension;
 * the guardian then restores only what it knows and leaves the rest alone.
 */
data class AppStateReport(
    val runAnyInBackground: String?,
    val standby: String?,
) {
    /** The pre-restriction state to persist, or null when nothing was read. */
    fun original(): GuardianOriginal? {
        val mode = runAnyInBackground.known()
        val bucket = standby.known()
        if (mode == null && bucket == null) return null
        return GuardianOriginal(
            runAnyInBackground = mode.orEmpty(),
            standby = bucket.orEmpty(),
        )
    }

    companion object {
        private const val UNKNOWN = "unknown"

        fun parse(text: String): AppStateReport {
            var mode: String? = null
            var standby: String? = null
            text.lineSequence().forEach { line ->
                val fields = line.trim().split('\t')
                if (fields.size != 2) return@forEach
                when (fields[0]) {
                    "runAnyInBackground" -> mode = fields[1]
                    "standby" -> standby = fields[1]
                }
            }
            return AppStateReport(
                runAnyInBackground = mode.known(),
                standby = standby.known(),
            )
        }

        private fun String?.known(): String? =
            this?.trim()?.takeIf { it.isNotEmpty() && it != UNKNOWN }
    }
}
