package com.idupi.app.data.inbox

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Capture-time silence (polish round T1): a silenced conversation is uploaded
 * digest-only, while the owner's own line is always a style sample.
 */
class InboxSilencePolicyTest {

    @Test
    fun `a silenced conversation is captured digest-only`() {
        assertTrue(InboxSilencePolicy.digestOnly(fromOwner = false, silenced = true))
    }

    @Test
    fun `an unsilenced conversation is captured normally`() {
        assertFalse(InboxSilencePolicy.digestOnly(fromOwner = false, silenced = false))
    }

    @Test
    fun `the owner's own line is never marked silent`() {
        assertFalse(InboxSilencePolicy.digestOnly(fromOwner = true, silenced = true))
    }
}
