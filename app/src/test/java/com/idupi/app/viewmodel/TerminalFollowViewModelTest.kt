package com.idupi.app.viewmodel

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.MainDispatcherRule
import com.idupi.app.domain.model.PtyTextEvent
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class TerminalFollowViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private lateinit var fake: FakeIduPiClient

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
    }

    @Test
    fun `prepare streams the tail then appends new lines`() = runTest {
        fake.ptyTextEvents = listOf(
            PtyTextEvent.Tail(listOf("line 1", "line 2")),
            PtyTextEvent.Lines(listOf("line 3")),
        )

        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-1")
        advanceUntilIdle()

        assertEquals(listOf("pty-1"), fake.ptyTextStreamIds)
        assertEquals(listOf("line 1", "line 2", "line 3"), viewModel.state.value.lines)
        assertTrue(viewModel.state.value.connected)
        assertFalse(viewModel.state.value.exited)
    }

    @Test
    fun `an exit event marks the terminal as finished with its code`() = runTest {
        fake.ptyTextEvents = listOf(
            PtyTextEvent.Lines(listOf("bye")),
            PtyTextEvent.Exit(3),
        )

        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-1")
        advanceUntilIdle()

        assertTrue(viewModel.state.value.exited)
        assertEquals(3, viewModel.state.value.exitCode)
        assertFalse(viewModel.state.value.connected)
    }

    @Test
    fun `send posts the text with a carriage return`() = runTest {
        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-9")
        advanceUntilIdle()

        viewModel.send("ls -la")
        advanceUntilIdle()

        assertEquals(listOf("pty-9" to "ls -la\r"), fake.ptyInputs)
    }

    @Test
    fun `two quick sends both reach the terminal in order`() = runTest {
        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-9")
        advanceUntilIdle()

        viewModel.send("one")
        viewModel.send("two")
        advanceUntilIdle()

        assertEquals(
            listOf("pty-9" to "one\r", "pty-9" to "two\r"),
            fake.ptyInputs,
        )
    }

    @Test
    fun `blank input is not sent`() = runTest {
        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-9")
        advanceUntilIdle()

        viewModel.send("   ")
        viewModel.send("")
        advanceUntilIdle()

        assertTrue(fake.ptyInputs.isEmpty())
    }

    @Test
    fun `re-entering the same id keeps one live stream`() = runTest {
        fake.ptyTextStreamHang = true
        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))

        viewModel.prepare("pty-1")
        advanceUntilIdle()
        viewModel.prepare("pty-1")
        advanceUntilIdle()

        assertEquals(1, fake.ptyTextStreamCalls)
        viewModel.detach()
    }

    @Test
    fun `a broken stream surfaces an error and drops the live flag`() = runTest {
        fake.failPtyTextStreamWith = RuntimeException("link down")

        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-1")
        advanceUntilIdle()

        assertFalse(viewModel.state.value.connected)
        assertNotNull(viewModel.state.value.error)
    }

    @Test
    fun `a failed input surfaces an error`() = runTest {
        val viewModel = TerminalFollowViewModel(FakeClientSource(fake))
        viewModel.prepare("pty-1")
        advanceUntilIdle()

        fake.failWith = RuntimeException("closed")
        viewModel.send("dir")
        advanceUntilIdle()

        assertNotNull(viewModel.state.value.error)
    }
}
