package com.idupi.app.data.xiaomi.pclink

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * PC-assisted link state machine (T9): start -> waiting -> scanning progress ->
 * ready -> claim, plus failed, expired and the 410-after-claim path. Pure JVM
 * so every transition the ViewModel drives is pinned without Android.
 */
class XiaomiPcLinkMachineTest {

    private val link = XiaomiPcLinkStart(
        linkId = "link-1",
        loginUrl = "https://account.xiaomi.com/longPolling/loginUrl?lp=secret",
        expiresAt = "2026-11-28T22:00:00.000Z",
    )

    private fun status(
        state: String,
        regionsDone: Int = 0,
        regionsTotal: Int = 8,
        deviceCount: Int = 0,
        error: String? = null,
    ) = XiaomiPcLinkStatus(
        linkId = "link-1",
        state = state,
        regionsDone = regionsDone,
        regionsTotal = regionsTotal,
        deviceCount = deviceCount,
        error = error,
    )

    @Test
    fun `a qr start waits for the login and asks to open it`() {
        val session = XiaomiPcLinkMachine.started(link, resumed = false, openLogin = true)

        assertEquals(XiaomiPcLinkPhase.WAITING, session.phase)
        assertTrue(session.openLoginRequested)
        assertTrue(session.active)
        assertFalse(session.terminal)
        assertTrue(session.canOpenLogin)
        assertEquals("Esperando el inicio de sesión…", session.statusLine())
    }

    @Test
    fun `a password start stays in the app`() {
        val session = XiaomiPcLinkMachine.started(link, resumed = false)

        assertFalse(session.openLoginRequested)
        assertFalse(session.canOpenLogin)
        assertEquals(XiaomiPcLinkPhase.WAITING, session.phase)
    }

    @Test
    fun `needs credentials asks for the account in the app`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_credentials"),
        )

        assertEquals(XiaomiPcLinkPhase.NEEDS_CREDENTIALS, session.phase)
        assertTrue(session.needsCredentials)
        assertTrue(session.active)
        assertFalse(session.canOpenLogin)
        assertEquals(
            "Escribe tu usuario y clave de Xiaomi para que la PC inicie sesión.",
            session.statusLine(),
        )
    }

    @Test
    fun `needs code asks for the email code`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_code"),
        )

        assertEquals(XiaomiPcLinkPhase.NEEDS_CODE, session.phase)
        assertTrue(session.needsCode)
        assertEquals("Escribe el código que Xiaomi envió a tu correo.", session.statusLine())
    }

    @Test
    fun `needs captcha carries a decodable image`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        val base64 = java.util.Base64.getEncoder().encodeToString(png)
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_captcha").copy(captchaImage = base64),
        )

        assertEquals(XiaomiPcLinkPhase.NEEDS_CAPTCHA, session.phase)
        assertTrue(session.needsCaptcha)
        assertArrayEquals(png, session.captchaBytes())
        assertEquals("Escribe el código de la imagen del captcha.", session.statusLine())
    }

    @Test
    fun `a data url captcha decodes too`() {
        val png = byteArrayOf(1, 2, 3, 4)
        val base64 = java.util.Base64.getEncoder().encodeToString(png)
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_captcha").copy(captchaImage = "data:image/png;base64,$base64"),
        )

        assertArrayEquals(png, session.captchaBytes())
    }

    @Test
    fun `an invalid captcha is ignored`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_captcha").copy(captchaImage = "not-base64!!"),
        )

        assertNull(session.captchaBytes())
    }

    @Test
    fun `the captcha clears when the scan starts`() {
        val captcha = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("needs_captcha").copy(captchaImage = "aGVsbG8="),
        )

        val scanning = XiaomiPcLinkMachine.applyStatus(captcha, status("scanning", regionsDone = 1))

        assertNull(scanning.captchaImage)
        assertNull(scanning.captchaBytes())
    }

    @Test
    fun `a resumed agent link waits without opening the browser by itself`() {
        val session = XiaomiPcLinkMachine.started(link, resumed = true)

        assertFalse(session.openLoginRequested)
        assertTrue(session.canOpenLogin)
        assertEquals(XiaomiPcLinkPhase.WAITING, session.phase)
    }

    @Test
    fun `scanning reports region progress`() {
        val waiting = XiaomiPcLinkMachine.started(link, resumed = true)
        val scanning = XiaomiPcLinkMachine.applyStatus(waiting, status("scanning", regionsDone = 3))

        assertEquals(XiaomiPcLinkPhase.SCANNING, scanning.phase)
        assertEquals(3, scanning.regionsDone)
        assertEquals(8, scanning.regionsTotal)
        assertEquals("Buscando equipos en 3/8 regiones…", scanning.statusLine())
        assertTrue(scanning.active)
        assertTrue(scanning.canOpenLogin)
    }

    @Test
    fun `a missing total falls back to the eight known regions`() {
        val waiting = XiaomiPcLinkMachine.started(link, resumed = true)
        val scanning = XiaomiPcLinkMachine.applyStatus(
            waiting,
            status("scanning", regionsDone = 2, regionsTotal = 0),
        )

        assertEquals(8, scanning.regionsTotal)
        assertEquals("Buscando equipos en 2/8 regiones…", scanning.statusLine())
    }

    @Test
    fun `ready reports the device count and needs one claim`() {
        val waiting = XiaomiPcLinkMachine.started(link, resumed = true)
        val scanning = XiaomiPcLinkMachine.applyStatus(waiting, status("scanning", regionsDone = 8))
        val ready = XiaomiPcLinkMachine.applyStatus(
            scanning,
            status("ready", regionsDone = 8, deviceCount = 7),
        )

        assertEquals(XiaomiPcLinkPhase.READY, ready.phase)
        assertEquals(7, ready.deviceCount)
        assertEquals("Listo: 7 equipos.", ready.statusLine())
        assertTrue(ready.isClaimable)
        assertFalse(ready.canOpenLogin)
    }

    @Test
    fun `one device is spoken in singular`() {
        val ready = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("ready", deviceCount = 1),
        )

        assertEquals("Listo: 1 equipo.", ready.statusLine())
    }

    @Test
    fun `claiming shows the final count and stops polling`() {
        val ready = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("ready", deviceCount = 7),
        )
        val claim = XiaomiPcLinkClaim(
            devices = listOf(XiaomiPcLinkClaimDevice(did = "123"), XiaomiPcLinkClaimDevice(did = "456")),
        )

        val claimed = XiaomiPcLinkMachine.claimed(ready, claim)

        assertEquals(XiaomiPcLinkPhase.CLAIMED, claimed.phase)
        assertEquals(2, claimed.deviceCount)
        assertTrue(claimed.terminal)
        assertFalse(claimed.isClaimable)
        assertFalse(claimed.canOpenLogin)
        assertEquals("Listo: 2 equipos.", claimed.statusLine())
    }

    @Test
    fun `a stale ready after the claim never asks for a second claim`() {
        val ready = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("ready", deviceCount = 2),
        )
        val claimed = XiaomiPcLinkMachine.claimed(ready, XiaomiPcLinkClaim(emptyList()))

        val again = XiaomiPcLinkMachine.applyStatus(claimed, status("ready", deviceCount = 2))

        assertEquals(XiaomiPcLinkPhase.CLAIMED, again.phase)
        assertFalse(again.isClaimable)
    }

    @Test
    fun `a 410 after ready means the link is gone`() {
        val ready = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("ready", deviceCount = 3),
        )

        val gone = XiaomiPcLinkMachine.gone(ready)

        assertEquals(XiaomiPcLinkPhase.EXPIRED, gone.phase)
        assertTrue(gone.terminal)
        assertFalse(gone.isClaimable)
        assertEquals("Ese enlace ya se usó o venció. Empieza de nuevo.", gone.statusLine())
    }

    @Test
    fun `a failed status keeps the server message`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("failed", error = "Xiaomi rechazó la sesión."),
        )

        assertEquals(XiaomiPcLinkPhase.FAILED, session.phase)
        assertTrue(session.terminal)
        assertEquals("Xiaomi rechazó la sesión.", session.statusLine())
    }

    @Test
    fun `a failed status without a message still explains itself`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("failed"),
        )

        assertEquals("No se pudo completar la vinculación.", session.statusLine())
    }

    @Test
    fun `expired is terminal`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("expired"),
        )

        assertEquals(XiaomiPcLinkPhase.EXPIRED, session.phase)
        assertTrue(session.terminal)
        assertEquals("El enlace venció. Empieza de nuevo.", session.statusLine())
    }

    @Test
    fun `an already claimed link explains where it went`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("claimed", deviceCount = 4),
        )

        assertEquals(XiaomiPcLinkPhase.CLAIMED, session.phase)
        assertEquals(4, session.deviceCount)
        assertTrue(session.terminal)
        assertEquals("Ese enlace ya se usó en otro teléfono.", session.statusLine())
    }

    @Test
    fun `an unknown state fails safely instead of polling forever`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("teleporting"),
        )

        assertEquals(XiaomiPcLinkPhase.FAILED, session.phase)
        assertEquals("La PC devolvió un estado desconocido.", session.statusLine())
    }

    @Test
    fun `region counts are clamped to the total`() {
        val session = XiaomiPcLinkMachine.applyStatus(
            XiaomiPcLinkMachine.started(link, resumed = true),
            status("scanning", regionsDone = 12, regionsTotal = 8),
        )

        assertEquals(8, session.regionsDone)
    }

    @Test
    fun `a legacy qr server falls back to the browser`() {
        val started = XiaomiPcLinkMachine.started(link, resumed = false)
        assertFalse(started.canOpenLogin)

        val fallback = XiaomiPcLinkMachine.browserFallback(started)

        assertEquals(XiaomiPcLinkPhase.WAITING, fallback.phase)
        assertTrue(fallback.browserLogin)
        assertTrue(fallback.openLoginRequested)
        assertTrue(fallback.canOpenLogin)
    }

    @Test
    fun `closing the card has no link to return to`() {
        assertNull(XiaomiPcLinkMachine.closed())
    }
}
