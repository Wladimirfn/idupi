package com.idupi.app.data.routines

import com.idupi.app.domain.model.PtyContext
import com.idupi.app.domain.model.PtyInfo
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Project "unfinished work" selection (task H1): pure over [PtyInfo]. */
class RoutineProjectReaderTest {

    private val zone = ZoneOffset.UTC
    private val nowMillis = java.time.Instant.parse("2026-12-03T15:00:00Z").toEpochMilli()

    private fun pty(
        id: String,
        project: String?,
        createdAt: String,
        alive: Boolean = true,
    ) = PtyInfo(
        id = id,
        alive = alive,
        createdAt = createdAt,
        context = PtyContext(project = project),
    )

    @Test
    fun `alive project terminals created today are candidates`() {
        val result = RoutineProjectReader().projects(
            listOf(pty("pty-1", "IDUPI", "2026-12-03T09:00:00Z")),
            zone,
            nowMillis,
        )
        assertEquals(1, result.size)
        assertEquals("pty-1", result.single().ptyId)
        assertEquals("IDUPI", result.single().projectName)
        assertEquals(
            java.time.Instant.parse("2026-12-03T09:00:00Z").toEpochMilli(),
            result.single().lastActiveMillis,
        )
    }

    @Test
    fun `dead, project-less and older terminals are ignored`() {
        val result = RoutineProjectReader().projects(
            listOf(
                pty("dead", "IDUPI", "2026-12-03T09:00:00Z", alive = false),
                pty("no-project", null, "2026-12-03T09:00:00Z"),
                pty("yesterday", "Óptico", "2026-12-02T09:00:00Z"),
            ),
            zone,
            nowMillis,
        )
        assertTrue(result.isEmpty())
    }
}
