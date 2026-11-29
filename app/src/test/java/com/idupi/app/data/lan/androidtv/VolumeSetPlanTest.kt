package com.idupi.app.data.lan.androidtv

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Absolute volume planning for Android TV: delta, clamp and stop conditions. */
class VolumeSetPlanTest {

    @Test
    fun `target clamps to the tv maximum and zero`() {
        assertEquals(15, VolumeSetPlan.target(current = 10, requested = 15, max = 100))
        assertEquals(100, VolumeSetPlan.target(current = 10, requested = 150, max = 100))
        assertEquals(0, VolumeSetPlan.target(current = 10, requested = -5, max = 100))
    }

    @Test
    fun `run reaches the target from the state frames`() = runTest {
        var level = 10
        var presses = 0
        val final = VolumeSetPlan.run(
            start = 10,
            target = 15,
            max = 100,
            read = { level },
            press = { direction ->
                presses++
                level += direction
            },
        )
        assertEquals(15, final)
        assertEquals(5, presses)
    }

    @Test
    fun `run uses the press count when no frame arrives`() = runTest {
        var presses = 0
        val final = VolumeSetPlan.run(
            start = 10,
            target = 12,
            max = 100,
            read = { null },
            press = { presses++ },
        )
        assertEquals(12, final)
        assertEquals(2, presses)
    }

    @Test
    fun `run stops after sixty presses`() = runTest {
        var presses = 0
        val final = VolumeSetPlan.run(
            start = 0,
            target = 100,
            max = 100,
            read = { null },
            press = { presses++ },
        )
        assertEquals(60, final)
        assertEquals(60, presses)
    }

    @Test
    fun `run goes down when the target is lower`() = runTest {
        var level = 20
        val final = VolumeSetPlan.run(
            start = 20,
            target = 18,
            max = 100,
            read = { level },
            press = { direction -> level += direction },
        )
        assertEquals(18, final)
    }
}
