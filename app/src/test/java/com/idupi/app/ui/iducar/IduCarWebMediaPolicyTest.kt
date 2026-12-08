package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarWebMediaPolicyTest {

    @Test
    fun `user agent drops the wv token and old version prefix`() {
        val default =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Version/4.0 Chrome/120.0.0.0 Mobile Safari/537.36 wv"

        val tuned = IduCarWebMediaPolicy.tunedUserAgent(default)

        assertFalse(tuned.contains("; wv"))
        assertFalse(tuned.contains("wv"))
        assertFalse(tuned.contains("Version/4.0"))
        assertTrue(tuned.contains("Chrome/120.0.0.0"))
        assertTrue(tuned.contains("Mobile Safari"))
    }

    @Test
    fun `already clean user agent is unchanged`() {
        val clean =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
        assertEquals(clean, IduCarWebMediaPolicy.tunedUserAgent(clean))
    }

    @Test
    fun `first media key press becomes pending`() {
        val (state, decision) = MediaKeyDebouncePolicy.onPress(
            MediaKeyPressState(),
            MediaKeyDebouncePolicy.KEY_MEDIA_PLAY_PAUSE,
            nowMillis = 1_000L,
        )
        assertEquals(WebMediaCommand.TOGGLE, state.pendingCommand)
        assertEquals(1_000L, state.pressedAtMillis)
        assertEquals(MediaKeyDecision.Pending(WebMediaCommand.TOGGLE), decision)
    }

    @Test
    fun `second press inside the window is a voice double tap`() {
        val (_, decision) = MediaKeyDebouncePolicy.onPress(
            MediaKeyPressState(WebMediaCommand.TOGGLE, 1_000L),
            MediaKeyDebouncePolicy.KEY_MEDIA_PLAY_PAUSE,
            nowMillis = 1_000L + MediaKeyDebouncePolicy.WINDOW_MILLIS,
        )
        assertEquals(MediaKeyDecision.VoiceDoubleTap, decision)
    }

    @Test
    fun `timeout before the window dispatches nothing`() {
        val (_, command) = MediaKeyDebouncePolicy.onTimeout(
            MediaKeyPressState(WebMediaCommand.NEXT, 1_000L),
            nowMillis = 1_000L + MediaKeyDebouncePolicy.WINDOW_MILLIS - 1,
        )
        assertNull(command)
    }

    @Test
    fun `timeout after the window dispatches the single action`() {
        val (state, command) = MediaKeyDebouncePolicy.onTimeout(
            MediaKeyPressState(WebMediaCommand.PREVIOUS, 1_000L),
            nowMillis = 1_000L + MediaKeyDebouncePolicy.WINDOW_MILLIS,
        )
        assertEquals(WebMediaCommand.PREVIOUS, command)
        assertNull(state.pendingCommand)
    }

    @Test
    fun `non media keys are ignored`() {
        val (_, decision) = MediaKeyDebouncePolicy.onPress(
            MediaKeyPressState(),
            keyCode = 66,
            nowMillis = 1_000L,
        )
        assertEquals(MediaKeyDecision.Ignored, decision)
    }
}
