package com.idupi.app.viewmodel

import com.idupi.app.data.lan.LanAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Per-device debounce for the redesigned remote (home-control T2). */
class HomeRemoteStateTest {

    @Test
    fun `one command in flight blocks the next key`() {
        val started = HomeRemoteState().start(LanAction.Home)!!
        assertEquals(1, started.inFlight)
        assertNull(started.start(LanAction.Back))
        assertNull(started.start(LanAction.PowerOff))
        assertNull(started.start(LanAction.Ok))
    }

    @Test
    fun `volume repeats while another command runs`() {
        val started = HomeRemoteState().start(LanAction.Home)!!
        val repeat = started.start(LanAction.VolumeUp())!!
        assertEquals(2, repeat.inFlight)
        val again = repeat.start(LanAction.VolumeDown())!!
        assertEquals(3, again.inFlight)
    }

    @Test
    fun `finish releases the gate and records the status`() {
        var state = HomeRemoteState().start(LanAction.Home)!!
        state = state.finish(ok = true, text = "Inicio.")
        assertEquals(0, state.inFlight)
        assertFalse(state.failed)
        assertEquals("Inicio.", state.status)
        // The gate is open again.
        assertEquals(1, state.start(LanAction.Back)?.inFlight)
    }

    @Test
    fun `a failed command keeps the failure in the fixed status line`() {
        var state = HomeRemoteState().start(LanAction.PowerOff)!!
        state = state.finish(ok = false, text = "La TV no respondió.")
        assertTrue(state.failed)
        assertEquals("La TV no respondió.", state.status)
    }

    @Test
    fun `two volume commands finish independently`() {
        var state = HomeRemoteState().start(LanAction.VolumeUp())!!
        state = state.start(LanAction.VolumeUp())!!
        assertEquals(2, state.inFlight)
        state = state.finish(ok = true, text = "Subiendo.")
        assertEquals(1, state.inFlight)
        state = state.finish(ok = true, text = "Subiendo.")
        assertEquals(0, state.inFlight)
    }

    @Test
    fun `the link pill starts offline and turns connected after a success`() {
        assertEquals(RemoteLink.OFFLINE, HomeRemoteState().link)
        var state = HomeRemoteState().start(LanAction.Home)!!
        assertEquals(RemoteLink.OFFLINE, state.link)
        state = state.finish(ok = true, text = "Inicio.")
        assertEquals(RemoteLink.CONNECTED, state.link)
        // A new command over a live link shows reconnecting.
        state = state.start(LanAction.Back)!!
        assertEquals(RemoteLink.RECONNECTING, state.link)
        state = state.finish(ok = true, text = "Atrás.")
        assertEquals(RemoteLink.CONNECTED, state.link)
    }

    @Test
    fun `a failure turns the pill offline until the next success`() {
        var state = HomeRemoteState().start(LanAction.Home)!!.finish(ok = true, text = "Inicio.")
        state = state.start(LanAction.PowerOff)!!.finish(ok = false, text = "La TV no respondió.")
        assertEquals(RemoteLink.OFFLINE, state.link)
        assertEquals("Sin conexión", RemoteLink.OFFLINE.label)
        state = state.start(LanAction.Home)!!.finish(ok = true, text = "Inicio.")
        assertEquals(RemoteLink.CONNECTED, state.link)
        assertEquals("Conectado", RemoteLink.CONNECTED.label)
        assertEquals("Reconectando…", RemoteLink.RECONNECTING.label)
    }
}
