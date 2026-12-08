package com.idupi.app.data.routines

import android.util.Log
import com.idupi.app.domain.model.PtyInfo
import java.time.Instant

/**
 * Reads the PC's live terminals and reduces them to the "unfinished work"
 * candidates (task H1). A terminal counts only when it covers a project
 * (`context.project`), is alive and was created today.
 *
 * The PTY list does not expose a last-output timestamp, so [PtyInfo.createdAt]
 * is the best available proxy for "when the owner last worked here": a
 * terminal opened this morning and left alone is exactly the case the owner
 * described. Nothing about the project or the terminal is logged.
 */
class RoutineProjectReader {

    fun projects(
        ptys: List<PtyInfo>,
        zone: java.time.ZoneId,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<RoutineProjectActivity> {
        val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
        return ptys.mapNotNull { pty ->
            if (!pty.alive) return@mapNotNull null
            val name = pty.context?.project?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val created = pty.createdAt?.let { runCatching { Instant.parse(it) }.getOrNull() }
                ?: return@mapNotNull null
            if (created.atZone(zone).toLocalDate() != today) return@mapNotNull null
            RoutineProjectActivity(
                ptyId = pty.id,
                projectName = name,
                lastActiveMillis = created.toEpochMilli(),
            )
        }
    }

    /** Swallows the client failure: a suggestion is never a reason to fail. */
    suspend fun read(
        load: suspend () -> List<PtyInfo>,
        zone: java.time.ZoneId,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<RoutineProjectActivity> = try {
        projects(load(), zone, nowMillis)
    } catch (error: Exception) {
        Log.d(TAG, "pty list unavailable: ${error.javaClass.simpleName}")
        emptyList()
    }

    private companion object {
        const val TAG = "RoutineProjects"
    }
}
