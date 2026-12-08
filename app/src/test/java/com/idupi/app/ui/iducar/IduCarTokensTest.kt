package com.idupi.app.ui.iducar

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarTokensTest {

    @Test
    fun `black and white have the maximum contrast`() {
        assertEquals(21f, IduCarTokens.contrast(Color.Black, Color.White), 0.01f)
        assertEquals(1f, IduCarTokens.contrast(Color.White, Color.White), 0.001f)
    }

    @Test
    fun `contrast is symmetric`() {
        val a = Color(0xFF1E293B)
        val b = Color(0xFFE2E8F0)
        assertEquals(
            IduCarTokens.contrast(a, b),
            IduCarTokens.contrast(b, a),
            0.0001f,
        )
    }

    @Test
    fun `readable text keeps a passing color`() {
        val text = IduCarTokens.readableText(Color.Black, Color.White)
        assertEquals(Color.Black, text)
    }

    @Test
    fun `readable text flips to black over white when the preferred color fails`() {
        val text = IduCarTokens.readableText(Color.White, Color.White)
        assertEquals(Color.Black, text)
        assertTrue(IduCarTokens.contrast(text, Color.White) >= IduCarTokens.MIN_TEXT_CONTRAST)
    }

    @Test
    fun `a low contrast pair is detectable`() {
        val ratio = IduCarTokens.contrast(Color(0xFF777777), Color(0xFF888888))
        assertTrue(ratio < IduCarTokens.MIN_TEXT_CONTRAST)
    }
}
