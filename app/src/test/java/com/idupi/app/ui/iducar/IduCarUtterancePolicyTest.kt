package com.idupi.app.ui.iducar

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarUtterancePolicyTest {

    @Test
    fun `only a completed utterance dismisses the spoken alert`() {
        assertTrue(IduCarUtterancePolicy.shouldDismiss(IduCarUtteranceOutcome.COMPLETED))
        assertFalse(IduCarUtterancePolicy.shouldDismiss(IduCarUtteranceOutcome.STOPPED))
        assertFalse(IduCarUtterancePolicy.shouldDismiss(IduCarUtteranceOutcome.ERROR))
    }
}
