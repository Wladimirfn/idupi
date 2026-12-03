package com.idupi.app.data.vehicle.obd

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Elm327SessionTest {

    private fun session(link: FakeObdLink) = Elm327Session(
        link = link,
        sleep = {},
        nowMillis = { 0L },
    )

    private fun scriptInit(
        link: FakeObdLink,
        probeReply: String = "41 00 BE 1F B8 10\r>",
        supportedReply: String = "41 00 BE 1F B8 10\r>",
        protocolReply: String = "A6\r>",
    ) {
        link.reply("ATZ", "ELM327 v1.5\r>")
        for (command in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
            link.reply(command, "OK\r>")
        }
        link.reply("0100", probeReply, supportedReply)
        link.reply("ATDPN", protocolReply)
    }

    @Test
    fun `full init happy path`() = runBlocking {
        val link = FakeObdLink()
        scriptInit(link)

        val result = session(link).initialize()

        assertEquals(
            Elm327Session.InitResult.Ready("ELM327 v1.5", "A6"),
            result,
        )
        assertEquals(
            listOf("ATZ", "ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0", "0100", "ATDPN"),
            link.commands,
        )
        assertTrue(4000L in link.readTimeouts)
        assertTrue(10000L in link.readTimeouts)
    }

    @Test
    fun `echo is stripped before parsing`() = runBlocking {
        val link = FakeObdLink(echo = true)
        scriptInit(link)

        val result = session(link).initialize()

        assertEquals(Elm327Session.InitResult.Ready("ELM327 v1.5", "A6"), result)
    }

    @Test
    fun `SEARCHING extends the probe deadline`() = runBlocking {
        val link = FakeObdLink()
        scriptInit(
            link,
            probeReply = "SEARCHING...\r",
            supportedReply = "41 00 BE 1F B8 10\r>",
        )
        link.reply("0100", "SEARCHING...\r", "41 00 BE 1F B8 10\r>", "41 00 BE 1F B8 10\r>")

        val result = session(link).initialize()

        assertEquals(Elm327Session.InitResult.Ready("ELM327 v1.5", "A6"), result)
        assertEquals(1, link.commands.count { it == "0100" })
        assertEquals(2, link.readTimeouts.count { it == 10000L })
    }

    @Test
    fun `BUS INIT also extends the probe deadline`() = runBlocking {
        val link = FakeObdLink()
        scriptInit(
            link,
            probeReply = "BUS INIT: ...\r",
            supportedReply = "41 00 BE 1F B8 10\r>",
        )
        link.reply(
            "0100",
            "BUS INIT: ...\r",
            "41 00 BE 1F B8 10\r>",
            "41 00 BE 1F B8 10\r>",
        )

        val result = session(link).initialize()

        assertEquals(Elm327Session.InitResult.Ready("ELM327 v1.5", "A6"), result)
        assertEquals(2, link.readTimeouts.count { it == 10000L })
    }

    @Test
    fun `no ATZ or ATI reply is adapter silent`() = runBlocking {
        val link = FakeObdLink(silent = true)

        val result = session(link).initialize()

        assertEquals(
            Elm327Session.InitResult.Failed(ObdErrorKind.ADAPTER_SILENT),
            result,
        )
        assertEquals(listOf("ATZ", "ATI"), link.commands)
    }

    @Test
    fun `adapter ok but no 41 00 is car silent`() = runBlocking {
        val link = FakeObdLink()
        link.reply("ATZ", "ELM327 v1.5\r>")
        for (command in listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")) {
            link.reply(command, "OK\r>")
        }
        link.reply("0100", "NO DATA\r>")

        val result = session(link).initialize()

        assertEquals(
            Elm327Session.InitResult.Failed(ObdErrorKind.CAR_SILENT),
            result,
        )
    }

    @Test
    fun `supported pids walk the pages while the next page bit is set`() = runBlocking {
        val link = FakeObdLink()
        link.reply("0100", "41 00 00 00 00 01\r>")
        link.reply("0120", "41 20 00 00 00 01\r>")
        link.reply("0140", "41 40 00 00 00 00\r>")

        val supported = session(link).supportedPids()

        assertEquals(setOf(0x20, 0x40), supported)
        assertEquals(listOf("0100", "0120", "0140"), link.commands)
    }

    @Test
    fun `multi frame replies are reassembled`() = runBlocking {
        val link = FakeObdLink()
        link.reply("010C", "0: 41 0C 1A\r1: F8 00 00\r>")

        val result = session(link).readPid(ObdPids.RPM)

        assertEquals(
            Elm327Session.PidResult.Data(listOf(0x1A, 0xF8, 0x00, 0x00)),
            result,
        )
    }

    @Test
    fun `NO DATA is a supported-pid miss, not a failure`() = runBlocking {
        val link = FakeObdLink()
        link.reply("0105", "NO DATA\r>")

        assertEquals(Elm327Session.PidResult.NoData, session(link).readPid(ObdPids.COOLANT))
    }

    @Test
    fun `a question mark is a failure and resync sends ATI`() = runBlocking {
        val link = FakeObdLink()
        link.reply("0105", "?\r>")
        link.reply("ATI", "ELM327 v1.5\r>")
        val session = session(link)

        assertEquals(Elm327Session.PidResult.Failure, session.readPid(ObdPids.COOLANT))
        assertTrue(session.resync())
        assertTrue("ATI" in link.commands)
    }

    @Test
    fun `protocol and battery voltage parse AT replies`() = runBlocking {
        val link = FakeObdLink()
        link.reply("ATDPN", "A6\r>")
        link.reply("ATRV", "12.6V\r>")
        val session = session(link)

        assertEquals("A6", session.protocol())
        assertEquals(12.6f, session.batteryVolts())
    }
}
