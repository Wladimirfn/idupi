package com.idupi.app.data.vehicle.obd

import com.idupi.app.data.vehicle.IduCarSignal
import com.idupi.app.data.vehicle.IduCarSignalBus
import com.idupi.app.data.vehicle.IduCarSignalSource
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ObdPollingEngineTest {

    private fun session(link: FakeObdLink) = Elm327Session(
        link = link,
        sleep = {},
        nowMillis = { 0L },
    )

    private fun engine(bus: IduCarSignalBus, link: FakeObdLink) = ObdPollingEngine(
        buses = { listOf(bus) },
        session = session(link),
        link = link,
        sleep = {},
        nowMillis = { 0L },
    )

    @Test
    fun `polling reads only the wanted pids`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        bus.want(IduCarSignal.SPEED_KMH)
        val link = FakeObdLink()
        link.reply("010D", "41 0D 50\r>")

        val outcome = engine(bus, link).pollOnce(
            supported = setOf(0x0D, 0x0C, 0x11, 0x05, 0x42),
            voltagePidSupported = true,
        )

        assertEquals(ObdPollingEngine.Outcome.Ok, outcome)
        assertEquals(listOf("010D"), link.commands)
        assertEquals(80f, bus.value(IduCarSignal.SPEED_KMH))
        assertEquals(
            IduCarSignalSource.OBD,
            bus.source(IduCarSignal.SPEED_KMH),
        )
    }

    @Test
    fun `coolant is polled in the slow slot`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        bus.want(IduCarSignal.COOLANT_C)
        val link = FakeObdLink()
        link.reply("0105", "41 05 7B\r>")

        engine(bus, link).pollOnce(supported = setOf(0x05), voltagePidSupported = false)

        assertEquals(listOf("0105"), link.commands)
        assertEquals(83f, bus.value(IduCarSignal.COOLANT_C))
    }

    @Test
    fun `voltage uses pid 42 or ATRV when unsupported`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        bus.want(IduCarSignal.VOLTAGE_V)

        val withPid = FakeObdLink()
        withPid.reply("0142", "41 42 2E E0\r>")
        engine(bus, withPid).pollOnce(setOf(0x42), voltagePidSupported = true)
        assertEquals(12f, bus.value(IduCarSignal.VOLTAGE_V))

        val fallbackBus = IduCarSignalBus(clock = { 0L })
        fallbackBus.want(IduCarSignal.VOLTAGE_V)
        val withAtrv = FakeObdLink()
        withAtrv.reply("ATRV", "12.6V\r>")
        engine(fallbackBus, withAtrv).pollOnce(emptySet(), voltagePidSupported = false)
        assertEquals(12.6f, fallbackBus.value(IduCarSignal.VOLTAGE_V))
    }

    @Test
    fun `disconnect clears OBD values and closes the link`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        bus.want(IduCarSignal.SPEED_KMH)
        val link = FakeObdLink()
        link.reply("010D", "41 0D 50\r>")
        val engine = engine(bus, link)
        engine.pollOnce(setOf(0x0D), voltagePidSupported = false)
        assertEquals(80f, bus.value(IduCarSignal.SPEED_KMH))

        engine.disconnect()

        assertNull(bus.value(IduCarSignal.SPEED_KMH))
        assertTrue(link.closed)
    }

    @Test
    fun `four consecutive failures declare the link lost and clear the values`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        bus.want(IduCarSignal.SPEED_KMH)
        val link = FakeObdLink()
        link.reply(
            "010D",
            "41 0D 50\r>",
            "?\r>",
            "?\r>",
            "?\r>",
            "?\r>",
        )
        link.reply(
            "ATI",
            "ELM327 v1.5\r>",
            "ELM327 v1.5\r>",
            "ELM327 v1.5\r>",
            "ELM327 v1.5\r>",
        )
        val engine = engine(bus, link)

        assertEquals(
            ObdPollingEngine.Outcome.Ok,
            engine.pollOnce(setOf(0x0D), voltagePidSupported = false),
        )
        repeat(3) {
            assertEquals(
                ObdPollingEngine.Outcome.Ok,
                engine.pollOnce(setOf(0x0D), voltagePidSupported = false),
            )
        }
        val lost = engine.pollOnce(setOf(0x0D), voltagePidSupported = false)

        assertTrue(lost is ObdPollingEngine.Outcome.Lost)
        assertEquals(4, (lost as ObdPollingEngine.Outcome.Lost).failures)
        assertNull(bus.value(IduCarSignal.SPEED_KMH))
        assertTrue(link.closed)
        assertEquals(4, link.commands.count { it == "ATI" })
    }

    @Test
    fun `no wanted signal does not touch the link`() = runBlocking {
        val bus = IduCarSignalBus(clock = { 0L })
        val link = FakeObdLink()

        val outcome = engine(bus, link).pollOnce(setOf(0x0D), voltagePidSupported = false)

        assertEquals(ObdPollingEngine.Outcome.Ok, outcome)
        assertTrue(link.commands.isEmpty())
    }
}
