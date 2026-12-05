package com.idupi.app.ui.iducar

import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarAgentTurnPolicyTest {

    @Test
    fun `the banner starts as Pensando and then shows seconds`() {
        assertEquals("Pensando…", IduCarAgentTurnBanner.THINKING)
        assertEquals("Pensando · 1 s", IduCarAgentTurnBanner.progress(1_000L, 0))
        assertEquals("Pensando · 40 s", IduCarAgentTurnBanner.progress(40_800L, 0))
    }

    @Test
    fun `the banner adds the step count with correct singular and plural`() {
        assertEquals("Pensando · 40 s · 1 paso", IduCarAgentTurnBanner.progress(40_000L, 1))
        assertEquals("Pensando · 40 s · 2 pasos", IduCarAgentTurnBanner.progress(40_000L, 2))
    }

    @Test
    fun `elapsed time never reads negative`() {
        assertEquals("Pensando · 0 s", IduCarAgentTurnBanner.progress(-5_000L, 0))
        assertEquals("Pensando · 0 s · 1 paso", IduCarAgentTurnBanner.progress(-1L, 1))
    }

    @Test
    fun `the slow notice is spoken once after six seconds`() {
        assertEquals(6_000L, IduCarAgentTurnBanner.SLOW_NOTICE_AFTER_MS)
        assertEquals(
            "Lo estoy pensando; te aviso cuando tenga la respuesta.",
            IduCarAgentTurnBanner.SLOW_NOTICE_REPLY,
        )
    }

    @Test
    fun `the log lines carry only fixed tokens and numbers`() {
        assertEquals("agent turn: started", IduCarAgentTurnLog.started())
        assertEquals(
            "agent turn: done outcome=answer elapsedMs=9500 steps=2",
            IduCarAgentTurnLog.done("answer", 9_500L, 2),
        )
        assertEquals(
            "agent turn: done outcome=action:route elapsedMs=40000 steps=0",
            IduCarAgentTurnLog.done("action:route", 40_000L, 0),
        )
        assertEquals(
            "agent turn: done outcome=stalled elapsedMs=0 steps=0",
            IduCarAgentTurnLog.done("stalled", -1L, -2),
        )
    }
}
