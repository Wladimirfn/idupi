package com.idupi.app.ui.iducar

import com.idupi.app.data.vehicle.nav.IduCarNavVoiceCommand
import org.junit.Assert.assertEquals
import org.junit.Test

class IduCarVoiceRoutePolicyTest {

    @Test
    fun `navigation commands win over every other branch`() {
        assertEquals(
            IduCarVoiceDecision.NAV_ROUTE,
            IduCarVoiceRoutePolicy.classify(
                nav = IduCarNavVoiceCommand.Navigate("Costanera"),
                hasCommandIntent = true,
                hasMediaIntent = true,
                bridgeReady = true,
            ),
        )
        assertEquals(
            IduCarVoiceDecision.NAV_CANCEL,
            IduCarVoiceRoutePolicy.classify(
                nav = IduCarNavVoiceCommand.Cancel,
                hasCommandIntent = false,
                hasMediaIntent = false,
                bridgeReady = true,
            ),
        )
    }

    @Test
    fun `command and media intents map to their own kinds`() {
        assertEquals(
            IduCarVoiceDecision.COMMAND,
            IduCarVoiceRoutePolicy.classify(
                nav = null,
                hasCommandIntent = true,
                hasMediaIntent = false,
                bridgeReady = true,
            ),
        )
        assertEquals(
            IduCarVoiceDecision.MEDIA,
            IduCarVoiceRoutePolicy.classify(
                nav = null,
                hasCommandIntent = false,
                hasMediaIntent = true,
                bridgeReady = true,
            ),
        )
    }

    @Test
    fun `the assistant branch follows bridge reachability`() {
        assertEquals(
            IduCarVoiceDecision.BRIDGE,
            IduCarVoiceRoutePolicy.classify(
                nav = null,
                hasCommandIntent = false,
                hasMediaIntent = false,
                bridgeReady = true,
            ),
        )
        assertEquals(
            IduCarVoiceDecision.ASSISTANT,
            IduCarVoiceRoutePolicy.classify(
                nav = null,
                hasCommandIntent = false,
                hasMediaIntent = false,
                bridgeReady = false,
            ),
        )
    }

    @Test
    fun `log line carries the decision, its source and elapsed time`() {
        assertEquals(
            "decision=NAV_ROUTE via=ai elapsedMs=1234",
            IduCarVoiceRoutePolicy.logLine(
                decision = IduCarVoiceDecision.NAV_ROUTE,
                elapsedMs = 1234L,
                source = IduCarVoiceSource.AI,
            ),
        )
        assertEquals(
            "decision=ASSISTANT via=fallback elapsedMs=0",
            IduCarVoiceRoutePolicy.logLine(
                decision = IduCarVoiceDecision.ASSISTANT,
                elapsedMs = -5L,
                source = IduCarVoiceSource.FALLBACK,
            ),
        )
    }

    @Test
    fun `voice sources use the log tokens the owner asked for`() {
        assertEquals("ai", IduCarVoiceSource.AI.token)
        assertEquals("fallback", IduCarVoiceSource.FALLBACK.token)
    }
}
