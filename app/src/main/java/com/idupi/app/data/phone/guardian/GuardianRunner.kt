package com.idupi.app.data.phone.guardian

import android.content.Context
import android.util.Log
import com.idupi.app.data.phone.shell.ShellBridgeClient
import com.idupi.app.data.phone.shell.ShellOperation
import com.idupi.app.data.phone.shell.ShellTopic
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Applies the guardian watch list through the shell bridge (phone-guardian T2).
 *
 * A pass re-applies every entry's level, measures MemAvailable before and after
 * with `info processes`, and records one report. Logs carry the tag
 * [TAG] with packages and counts only, never labels or message content.
 */
class GuardianRunner(
    context: Context,
    private val store: GuardianStore = GuardianStore(context),
    private val bridge: ShellBridgeClient = ShellBridgeClient.get(context),
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {

    suspend fun runPass(screenOff: Boolean): GuardianReport = withContext(Dispatchers.IO) {
        val entries = store.load().entries
        val before = availableMb()
        var failures = 0
        for (entry in entries) {
            val prepared = ensureOriginal(entry)
            if (!apply(GuardianPlan.steps(prepared, screenOff))) {
                failures++
                Log.w(TAG, "step failed pkg=${entry.packageName} level=${entry.level.wire}")
            }
        }
        val after = availableMb()
        val report = GuardianReport(
            apps = entries.size,
            failures = failures,
            ramBeforeMb = before,
            ramAfterMb = after,
            atMillis = nowMillis(),
        )
        store.saveReport(report)
        Log.i(
            TAG,
            "pass screenOff=$screenOff apps=${entries.size} failures=$failures " +
                "ram=$before->$after",
        )
        report
    }

    /** Applies one entry immediately (add or level change from Ajustes). */
    suspend fun applyEntry(entry: GuardianEntry, screenOff: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            val prepared = ensureOriginal(entry)
            val ok = apply(GuardianPlan.steps(prepared, screenOff))
            Log.i(TAG, "entry pkg=${entry.packageName} level=${entry.level.wire} ok=$ok")
            ok
        }

    /**
     * Restores one row using its recorded original. Callers that remove the row
     * pass it here before dropping it from the store.
     */
    suspend fun restoreEntry(entry: GuardianEntry): Boolean = withContext(Dispatchers.IO) {
        val ok = apply(GuardianPlan.restore(entry))
        Log.i(TAG, "restore pkg=${entry.packageName} exact=true ok=$ok")
        ok
    }

    /** Restores a package with the legacy allow/active pair (no recorded row). */
    suspend fun restorePackage(packageName: String): Boolean = withContext(Dispatchers.IO) {
        val ok = apply(GuardianPlan.restore(packageName))
        Log.i(TAG, "restore pkg=$packageName exact=false ok=$ok")
        ok
    }

    /** Toggle off: every watched package goes back to normal, list kept. */
    suspend fun restoreAll(): GuardianReport = withContext(Dispatchers.IO) {
        val entries = store.load().entries
        val before = availableMb()
        var failures = 0
        for (entry in entries) {
            if (!apply(GuardianPlan.restore(entry))) failures++
        }
        val after = availableMb()
        val report = GuardianReport(
            apps = entries.size,
            failures = failures,
            ramBeforeMb = before,
            ramAfterMb = after,
            atMillis = nowMillis(),
        )
        store.saveReport(report)
        Log.i(TAG, "restore all apps=${entries.size} failures=$failures ram=$before->$after")
        report
    }

    /**
     * Reads the package's current AppOps mode and standby bucket once, before
     * the first restriction, and persists them. A failed read leaves the row
     * without an original; restore then falls back to allow/active.
     */
    private suspend fun ensureOriginal(entry: GuardianEntry): GuardianEntry {
        if (entry.level == GuardianLevel.NONE || entry.original != null) return entry
        val result = bridge.execute(ShellOperation.AppState(entry.packageName)).getOrNull()
        if (result?.ok != true) return entry
        val original = AppStateReport.parse(result.text).original() ?: return entry
        store.setOriginal(entry.packageName, original)
        Log.i(TAG, "original pkg=${entry.packageName}")
        return entry.copy(original = original)
    }

    private suspend fun apply(steps: List<ShellOperation>): Boolean {
        var ok = true
        for (step in steps) {
            val result = bridge.execute(step).getOrNull()
            if (result?.ok != true) ok = false
        }
        return ok
    }

    private suspend fun availableMb(): Long? {
        val result = bridge.execute(ShellOperation.Info(ShellTopic.PROCESSES)).getOrNull()
            ?: return null
        if (!result.ok) return null
        return ProcessInfoReport.parse(result.text).availableMb
    }

    companion object {
        const val TAG = "IdupiGuardian"
    }
}

/** Exposed for the phone command executor's pass-report text. */
fun GuardianReport.commandText(): String {
    val before = ramBeforeMb?.let(::mbLabel) ?: "—"
    val after = ramAfterMb?.let(::mbLabel) ?: "—"
    return "Guardián: $apps apps, $failures fallos. RAM $before -> $after."
}

/** The Ajustes "último pase" line and the tail of `guardian list`. */
fun GuardianReport.lineText(): String {
    val before = ramBeforeMb?.let(::mbLabel) ?: "—"
    val after = ramAfterMb?.let(::mbLabel) ?: "—"
    return "Último pase: $apps apps, $failures fallos. RAM $before -> $after."
}

/** Exposed for the command's list result. */
fun guardianListText(state: GuardianState): String {
    if (state.entries.isEmpty()) return "Guardián: no hay apps en la lista."
    val rows = state.entries
        .sortedBy { it.packageName }
        .joinToString("\n") { "${it.packageName}\t${it.level.wire}\t${it.source.wire}" }
    val last = state.lastReport?.lineText()
    return buildString {
        append("Guardián: ${state.entries.size} apps.\n$rows")
        if (last != null) append("\n$last")
    }
}

private fun mbLabel(mb: Long): String = "$mb MB"
