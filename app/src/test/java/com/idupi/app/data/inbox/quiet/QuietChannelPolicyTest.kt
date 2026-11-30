package com.idupi.app.data.inbox.quiet

import com.idupi.app.data.phone.shell.NotificationChannelInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T7b quiet policy: which channels are lowered, which are never touched, and
 * the ledger bookkeeping that survives partial bridge failures.
 */
class QuietChannelPolicyTest {

    private fun channel(
        id: String,
        name: String = id,
        importance: Int,
        ringtone: Boolean = false,
    ) = NotificationChannelInfo(id = id, name = name, importance = importance, ringtone = ringtone)

    @Test
    fun `only channels above MIN are lowered`() {
        assertFalse(QuietChannelPolicy.shouldLower(0, ringtone = false))
        assertFalse(QuietChannelPolicy.shouldLower(1, ringtone = false))
        assertTrue(QuietChannelPolicy.shouldLower(2, ringtone = false))
        assertTrue(QuietChannelPolicy.shouldLower(3, ringtone = false))
        assertTrue(QuietChannelPolicy.shouldLower(4, ringtone = false))
        assertTrue(QuietChannelPolicy.shouldLower(5, ringtone = false))
    }

    @Test
    fun `ringtone channels are never lowered`() {
        assertFalse(QuietChannelPolicy.shouldLower(5, ringtone = true))
        assertFalse(QuietChannelPolicy.shouldLower(3, ringtone = true))
    }

    @Test
    fun `call channels are detected by category or id and name markers`() {
        assertTrue(QuietChannelPolicy.isCallChannel("call", "messages", "Mensajes"))
        assertTrue(QuietChannelPolicy.isCallChannel("CALL", null, null))
        assertTrue(QuietChannelPolicy.isCallChannel(null, "incoming_call", "Llamadas"))
        assertTrue(QuietChannelPolicy.isCallChannel(null, "voip", "Voz"))
        assertTrue(QuietChannelPolicy.isCallChannel(null, "ring", "Timbre"))
        assertTrue(QuietChannelPolicy.isCallChannel(null, "x", "Llamadas entrantes"))
        assertFalse(QuietChannelPolicy.isCallChannel(null, "messages", "Mensajes"))
        assertFalse(QuietChannelPolicy.isCallChannel(null, "promo", "Ofertas"))
        assertFalse(QuietChannelPolicy.isCallChannel(null, null, null))
    }

    @Test
    fun `the enable plan keeps high channels and skips ringtone and call channels`() {
        val channels = listOf(
            channel("none", importance = 0),
            channel("min", importance = 1),
            channel("low", importance = 2),
            channel("default", importance = 3),
            channel("high", importance = 4),
            channel("max", importance = 5),
            channel("ringtone", importance = 5, ringtone = true),
            channel("incoming_call", importance = 5),
        )

        assertEquals(
            listOf("low", "default", "high", "max"),
            QuietChannelPolicy.channelsToLower(channels).map { it.id },
        )
    }

    @Test
    fun `a record keeps the original importance and skips what must not change`() {
        assertEquals(
            QuietChannelRecord("com.whatsapp", "messages", 4),
            QuietChannelPolicy.recordFor("com.whatsapp", channel("messages", importance = 4)),
        )
        assertEquals(
            QuietChannelRecord("com.whatsapp", "low", 2),
            QuietChannelPolicy.recordFor("com.whatsapp", channel("low", importance = 2)),
        )
        assertNull(QuietChannelPolicy.recordFor("com.whatsapp", channel("min", importance = 1)))
        assertNull(
            QuietChannelPolicy.recordFor(
                "com.whatsapp",
                channel("ring", importance = 5, ringtone = true),
            )
        )
        assertNull(
            QuietChannelPolicy.recordFor("com.whatsapp", channel("incoming_call", importance = 5))
        )
    }

    @Test
    fun `followed ids resolve to packages and unknown ids without dots are dropped`() {
        assertEquals(
            listOf("com.example.chat", "com.google.android.gm", "com.whatsapp"),
            QuietChannelPolicy.packagesOf(
                setOf("whatsapp", "gmail", "com.example.chat", "not-a-package"),
            ),
        )
    }

    @Test
    fun `a partial restore keeps only the channels that did not come back`() {
        val records = listOf(
            QuietChannelRecord("com.whatsapp", "messages", 4),
            QuietChannelRecord("com.whatsapp", "promo", 3),
            QuietChannelRecord("com.google.android.gm", "mail", 5),
        )
        val restored = setOf(
            QuietChannelKey("com.whatsapp", "messages"),
            QuietChannelKey("com.google.android.gm", "mail"),
        )

        assertEquals(
            listOf(QuietChannelRecord("com.whatsapp", "promo", 3)),
            QuietChannelPolicy.remainingAfterRestore(records, restored),
        )
    }

    @Test
    fun `records of deleted channels or apps are dropped after a restore attempt`() {
        assertTrue(
            QuietChannelPolicy.shouldDropUnrestorable(
                "No existe el canal promo en com.whatsapp."
            )
        )
        assertTrue(
            QuietChannelPolicy.shouldDropUnrestorable(
                "No se encontró el paquete com.example.chat."
            )
        )
        assertTrue(
            QuietChannelPolicy.shouldDropUnrestorable(
                "paquete protegido"
            )
        )
        assertFalse(
            QuietChannelPolicy.shouldDropUnrestorable(
                "No se pudo cambiar el canal promo de com.whatsapp: " +
                    "SecurityException (sin permiso)."
            )
        )
        assertFalse(QuietChannelPolicy.shouldDropUnrestorable(null))
    }
}
