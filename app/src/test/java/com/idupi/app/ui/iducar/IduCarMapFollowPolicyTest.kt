package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarMapFollowPolicyTest {

    @Test
    fun `the focused map starts following the car`() {
        val state = IduCarMapFollowPolicy.reset()
        assertTrue(state.following)
        assertNull(state.lastInteractionElapsedMs)
    }

    @Test
    fun `a manual pan or zoom pauses follow and records the time`() {
        val state = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 5_000L,
        )
        assertFalse(state.following)
        assertEquals(5_000L, state.lastInteractionElapsedMs)
    }

    @Test
    fun `the recenter control resumes follow`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 5_000L,
        )
        val resumed = IduCarMapFollowPolicy.recenter(paused)
        assertTrue(resumed.following)
        assertNull(resumed.lastInteractionElapsedMs)
    }

    @Test
    fun `the map auto recenters after twenty seconds while moving`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 1_000L,
        )
        assertFalse(
            IduCarMapFollowPolicy.shouldAutoRecenter(paused, 20_999L, moving = true),
        )
        val decision = IduCarMapFollowPolicy.step(paused, 21_000L, moving = true)
        assertTrue(decision.recenter)
        assertTrue(decision.state.following)
        assertNull(decision.state.lastInteractionElapsedMs)
    }

    @Test
    fun `a paused map waits the full idle window`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 10_000L,
        )
        assertFalse(
            IduCarMapFollowPolicy.shouldAutoRecenter(paused, 29_999L, moving = true),
        )
        assertTrue(
            IduCarMapFollowPolicy.shouldAutoRecenter(paused, 30_000L, moving = true),
        )
    }

    @Test
    fun `a stopped car never auto recenters`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 1_000L,
        )
        assertFalse(
            IduCarMapFollowPolicy.shouldAutoRecenter(paused, 60_000L, moving = false),
        )
        assertFalse(IduCarMapFollowPolicy.step(paused, 60_000L, moving = false).recenter)
    }

    @Test
    fun `a following map never recenters by itself`() {
        val following = IduCarMapFollowPolicy.reset()
        assertFalse(
            IduCarMapFollowPolicy.shouldAutoRecenter(following, 60_000L, moving = true),
        )
    }

    @Test
    fun `a backwards clock does not force a recenter`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 50_000L,
        )
        assertFalse(
            IduCarMapFollowPolicy.shouldAutoRecenter(paused, 10_000L, moving = true),
        )
    }

    @Test
    fun `focus resets follow for the next visit`() {
        val paused = IduCarMapFollowPolicy.onUserInteraction(
            IduCarMapFollowPolicy.reset(),
            nowElapsedMs = 5_000L,
        )
        assertFalse(paused.following)
        assertTrue(IduCarMapFollowPolicy.reset().following)
    }
}
