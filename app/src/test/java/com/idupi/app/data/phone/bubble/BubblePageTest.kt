package com.idupi.app.data.phone.bubble

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BubblePageTest {
    @Test
    fun `swipe left from notices and right from chat to switch pages`() {
        val notices = gesture(BubblePage.NOTICES)
        val chat = gesture(BubblePage.CHAT)

        assertTrue(notices.drag(-25f, 3f))
        assertEquals(BubblePage.CHAT, notices.destination(-60f))
        assertTrue(chat.drag(25f, 3f))
        assertEquals(BubblePage.NOTICES, chat.destination(60f))
    }

    @Test
    fun `short and outward swipes do not switch pages`() {
        val notices = gesture(BubblePage.NOTICES)
        val chat = gesture(BubblePage.CHAT)

        assertTrue(notices.drag(-25f, 3f))
        assertNull(notices.destination(-40f))
        assertNull(notices.destination(60f))
        assertTrue(chat.drag(-25f, 2f))
        assertNull(chat.destination(-60f))
    }

    @Test
    fun `vertical movement does not switch pages`() {
        val notices = gesture(BubblePage.NOTICES)

        assertFalse(notices.drag(2f, 30f))
        assertFalse(notices.drag(-70f, 38f))
        assertNull(notices.destination(-70f))
    }

    @Test
    fun `the glass indicator follows and reverses with the drag between the two slots`() {
        val notices = gesture(BubblePage.NOTICES)
        val chat = gesture(BubblePage.CHAT)

        assertEquals(0.5f, notices.indicator(-25f))
        assertEquals(0.25f, notices.indicator(-12.5f))
        assertEquals(0f, notices.indicator(25f))
        assertEquals(1f, notices.indicator(-80f))
        assertEquals(0.5f, chat.indicator(25f))
        assertEquals(0.75f, chat.indicator(12.5f))
        assertEquals(1f, chat.indicator(-25f))
        assertEquals(0f, chat.indicator(80f))
    }

    private fun gesture(page: BubblePage) = BubblePageGesture(page, touchSlop = 8f, distance = 50f)
}
