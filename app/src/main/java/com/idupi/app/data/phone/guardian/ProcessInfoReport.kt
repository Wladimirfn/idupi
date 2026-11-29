package com.idupi.app.data.phone.guardian

/** One line of the helper's `info processes` output. */
data class ProcessInfoLine(
    val packageName: String,
    val label: String,
    val mb: Long,
    val state: String,
)

/**
 * Parser for the helper's `info processes` text (phone-guardian T2):
 * `mem<TAB>availableMB<TAB>totalMB`, then
 * `package<TAB>label<TAB>MB<TAB>state`.
 *
 * The guardian only needs the available MB before/after a pass; the process
 * rows are exposed too so the screen/agent can show them. Malformed lines are
 * skipped instead of failing the whole read.
 */
data class ProcessInfoReport(
    val availableMb: Long?,
    val totalMb: Long?,
    val processes: List<ProcessInfoLine>,
) {
    companion object {
        fun parse(text: String): ProcessInfoReport {
            var available: Long? = null
            var total: Long? = null
            val processes = mutableListOf<ProcessInfoLine>()
            text.lineSequence().forEach { line ->
                if (line.isBlank()) return@forEach
                val fields = line.split('\t')
                if (fields.size == 3 && fields[0] == "mem") {
                    available = fields[1].toLongOrNull()
                    total = fields[2].toLongOrNull()
                    return@forEach
                }
                if (fields.size == 4) {
                    val mb = fields[2].toLongOrNull() ?: return@forEach
                    processes += ProcessInfoLine(
                        packageName = fields[0],
                        label = fields[1],
                        mb = mb,
                        state = fields[3],
                    )
                }
            }
            return ProcessInfoReport(
                availableMb = available,
                totalMb = total,
                processes = processes,
            )
        }
    }
}
