package com.idupi.app.ui.iducar.model

import com.idupi.app.ui.iducar.model.IduCarDriveScene.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarFramePacerTest {

    private fun input(
        mode: Mode = Mode.PARKED,
        dragging: Boolean = false,
        blending: Boolean = false,
        loading: Boolean = false,
        dirty: Boolean = false,
        since: Long = 0L,
    ) = IduCarFramePacer.Input(
        mode = mode,
        dragging = dragging,
        blending = blending,
        loading = loading,
        dirty = dirty,
        sinceLastFrameNanos = since,
    )

    @Test
    fun `parked and idle renders nothing until the heartbeat`() {
        assertFalse(IduCarFramePacer.shouldRender(input(since = 0L)))
        assertFalse(IduCarFramePacer.shouldRender(input(since = 999_999_999L)))
        assertTrue(IduCarFramePacer.shouldRender(input(since = 1_000_000_000L)))
    }

    @Test
    fun `a dirty flag renders on the next vsync even when parked`() {
        assertTrue(IduCarFramePacer.shouldRender(input(dirty = true, since = 0L)))
    }

    @Test
    fun `a dirty flag wins over the active cap while moving`() {
        assertTrue(
            IduCarFramePacer.shouldRender(
                input(mode = Mode.MOVING, dirty = true, since = 1_000_000L),
            ),
        )
    }

    @Test
    fun `dragging is capped at 30 fps`() {
        val dragging = input(dragging = true)
        assertFalse(IduCarFramePacer.shouldRender(dragging.copy(sinceLastFrameNanos = 16_666_666L)))
        assertTrue(IduCarFramePacer.shouldRender(dragging.copy(sinceLastFrameNanos = 33_333_333L)))
    }

    @Test
    fun `a blend transition is capped at 30 fps`() {
        val blending = input(blending = true)
        assertFalse(IduCarFramePacer.shouldRender(blending.copy(sinceLastFrameNanos = 20_000_000L)))
        assertTrue(IduCarFramePacer.shouldRender(blending.copy(sinceLastFrameNanos = 33_333_333L)))
    }

    @Test
    fun `driving is capped at 30 fps, not the parked heartbeat`() {
        val moving = input(mode = Mode.MOVING)
        assertEquals(IduCarFramePacer.ACTIVE_INTERVAL_NANOS, IduCarFramePacer.intervalNanos(moving))
        assertFalse(IduCarFramePacer.shouldRender(moving.copy(sinceLastFrameNanos = 16_666_666L)))
        assertTrue(IduCarFramePacer.shouldRender(moving.copy(sinceLastFrameNanos = 33_333_333L)))
    }

    @Test
    fun `an asset still loading keeps rendering at the active cap`() {
        val loading = input(loading = true)
        assertFalse(IduCarFramePacer.shouldRender(loading.copy(sinceLastFrameNanos = 10_000_000L)))
        assertTrue(IduCarFramePacer.shouldRender(loading.copy(sinceLastFrameNanos = 33_333_333L)))
    }

    @Test
    fun `the parked idle interval is the 1 fps heartbeat`() {
        assertEquals(
            IduCarFramePacer.IDLE_HEARTBEAT_NANOS,
            IduCarFramePacer.intervalNanos(input()),
        )
    }

    @Test
    fun `the active cap is about 30 fps`() {
        assertEquals(33_333_333L, IduCarFramePacer.ACTIVE_INTERVAL_NANOS)
        assertEquals(1_000_000_000L, IduCarFramePacer.IDLE_HEARTBEAT_NANOS)
    }
}
