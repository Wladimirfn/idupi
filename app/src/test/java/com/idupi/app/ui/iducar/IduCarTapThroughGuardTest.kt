package com.idupi.app.ui.iducar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarTapThroughGuardTest {

    @Test
    fun `input is ignored during the first 400 milliseconds after leaving immersive`() {
        val exitAt = 10_000L
        assertTrue(IduCarTapThroughGuard.isBlocked(exitAt, exitAt))
        assertTrue(IduCarTapThroughGuard.isBlocked(exitAt, exitAt + 1L))
        assertTrue(IduCarTapThroughGuard.isBlocked(exitAt, exitAt + 399L))
        assertTrue(IduCarTapThroughGuard.isBlocked(exitAt, exitAt + 400L))
    }

    @Test
    fun `input is accepted after the window`() {
        val exitAt = 10_000L
        assertFalse(IduCarTapThroughGuard.isBlocked(exitAt, exitAt + 401L))
    }

    @Test
    fun `no previous exit never blocks`() {
        assertFalse(IduCarTapThroughGuard.isBlocked(0L, 5_000L))
    }
}
