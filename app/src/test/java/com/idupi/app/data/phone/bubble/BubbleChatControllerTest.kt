package com.idupi.app.data.phone.bubble

import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.data.phone.approval.OwnerTurnRegistry
import com.idupi.app.data.phone.memory.ConversationTurn
import com.idupi.app.data.phone.memory.PhoneMemoryRepository
import com.idupi.app.domain.model.PhoneAgentTurn
import com.idupi.app.domain.model.PhoneAgentTurnStartResult
import com.idupi.app.domain.model.PhoneAgentTurnStatus
import com.idupi.app.domain.model.PhoneAgentTurnStep
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The bubble chat reducer (phone-bubble T6): one owner request becomes a POST,
 * then a long poll until a terminal status, rendered as owner text, step lines,
 * the answer, or an error the owner can retry.
 *
 * The controller takes its scope from the test, so `delay()` in the poll retry
 * runs on virtual time and the assertions are deterministic.
 */
class BubbleChatControllerTest {

    private lateinit var fake: FakeIduPiClient

    @Before
    fun setUp() {
        fake = FakeIduPiClient()
        OwnerTurnRegistry.clear()
    }

    @After
    fun tearDown() {
        OwnerTurnRegistry.clear()
    }

    private fun TestScope.controller(): BubbleChatController =
        BubbleChatController(
            clientSource = FakeClientSource(fake),
            scope = this,
            pollWaitSeconds = 25,
            retryDelayMillis = 2_000L,
        )

    private fun step(kind: String, summary: String) =
        PhoneAgentTurnStep(at = "2026-11-26T12:00:00.000Z", kind = kind, summary = summary)

    private fun turn(
        id: String = "pat-1a2b3c4d5e6f",
        status: String = PhoneAgentTurnStatus.RUNNING,
        text: String = "revisa mi correo",
        steps: List<PhoneAgentTurnStep> = emptyList(),
        answer: String = "",
        error: String? = null,
    ) = PhoneAgentTurn(
        id = id,
        text = text,
        status = status,
        answer = answer,
        steps = steps,
        error = error,
    )

    @Test
    fun `send posts the request and follows it to the answer`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.RUNNING, steps = listOf(step("started", "Pedido iniciado")))
        }
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(
                status = PhoneAgentTurnStatus.RUNNING,
                steps = listOf(
                    step("started", "Pedido iniciado"),
                    step("cli", "screen"),
                ),
            )
        }
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(
                status = PhoneAgentTurnStatus.DONE,
                steps = listOf(
                    step("started", "Pedido iniciado"),
                    step("cli", "screen"),
                    step("answer", "Respuesta lista"),
                ),
                answer = "Tienes 3 correos sin leer.",
            )
        }

        controller.send("  revisa mi correo  ")
        advanceUntilIdle()

        assertEquals(listOf("revisa mi correo"), fake.startedPhoneTurns)
        assertEquals(
            listOf(
                "pat-1a2b3c4d5e6f" to 25,
                "pat-1a2b3c4d5e6f" to 25,
                "pat-1a2b3c4d5e6f" to 25,
            ),
            fake.phoneTurnPolls,
        )
        val state = controller.state.value
        assertEquals(BubbleChatPhase.DONE, state.phase)
        assertEquals(
            listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "revisa mi correo"),
                BubbleChatMessage(BubbleMessageRole.STEP, "Pedido iniciado"),
                BubbleChatMessage(BubbleMessageRole.STEP, "screen"),
                BubbleChatMessage(BubbleMessageRole.ANSWER, "Tienes 3 correos sin leer."),
            ),
            state.messages,
        )
        assertFalse(state.canRetry)
        assertNull(state.statusLine())
    }

    @Test
    fun `the thinking line is shown only while the turn runs`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("hola")
        runCurrent()

        assertEquals(BubbleChatPhase.RUNNING, controller.state.value.phase)
        assertEquals(BubbleChatController.MESSAGE_THINKING, controller.state.value.statusLine())

        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(BubbleChatPhase.DONE, controller.state.value.phase)
        assertNull(controller.state.value.statusLine())
    }

    @Test
    fun `an unavailable agent shows the 503 copy and allows retry`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Unavailable(PhoneAgentTurnStartResult.MESSAGE_UNAVAILABLE)
        )

        controller.send("revisa mi correo")
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(BubbleChatPhase.FAILED, state.phase)
        assertEquals(
            listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "revisa mi correo"),
                BubbleChatMessage(
                    BubbleMessageRole.ERROR,
                    "El agente del teléfono no está disponible en la PC.",
                ),
            ),
            state.messages,
        )
        assertTrue(state.canRetry)
    }

    @Test
    fun `invalid text maps to the invalid copy`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Invalid(PhoneAgentTurnStartResult.MESSAGE_INVALID)
        )

        controller.send("x")
        advanceUntilIdle()

        assertEquals(
            BubbleChatMessage(
                BubbleMessageRole.ERROR,
                "Escribe un pedido de hasta 2000 caracteres.",
            ),
            controller.state.value.messages.last(),
        )
        assertTrue(controller.state.value.canRetry)
    }

    @Test
    fun `a transport failure while posting maps to the connection copy`() = runTest {
        fake.failPhoneTurnStartWith = IOException("pc off")
        val controller = controller()

        controller.send("hola")
        advanceUntilIdle()

        assertEquals(BubbleChatPhase.FAILED, controller.state.value.phase)
        assertEquals(
            BubbleChatMessage(BubbleMessageRole.ERROR, PhoneAgentTurnStartResult.MESSAGE_CONNECTION),
            controller.state.value.messages.last(),
        )
        assertTrue(controller.state.value.canRetry)
    }

    @Test
    fun `a failed turn shows the failure copy and no answer`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(
                status = PhoneAgentTurnStatus.FAILED,
                steps = listOf(step("started", "Pedido iniciado")),
                error = "agent failed",
            )
        }

        controller.send("hola")
        advanceUntilIdle()

        val state = controller.state.value
        assertEquals(BubbleChatPhase.FAILED, state.phase)
        assertEquals(
            listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "hola"),
                BubbleChatMessage(BubbleMessageRole.STEP, "Pedido iniciado"),
                BubbleChatMessage(BubbleMessageRole.ERROR, BubbleChatController.MESSAGE_FAILED),
            ),
            state.messages,
        )
        assertTrue(state.canRetry)
        assertEquals(1, fake.phoneTurnPolls.size)
    }

    @Test
    fun `a cancelled turn stops polling and explains it`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.CANCELLED)
        }

        controller.send("hola")
        advanceUntilIdle()

        assertEquals(BubbleChatPhase.FAILED, controller.state.value.phase)
        assertEquals(
            BubbleChatMessage(BubbleMessageRole.ERROR, BubbleChatController.MESSAGE_CANCELLED),
            controller.state.value.messages.last(),
        )
        assertEquals(1, fake.phoneTurnPolls.size)
    }

    @Test
    fun `a transient poll failure retries instead of failing the turn`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ -> throw IOException("wifi blip") }
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("hola")
        advanceUntilIdle()

        assertEquals(2, fake.phoneTurnPolls.size)
        assertEquals(BubbleChatPhase.DONE, controller.state.value.phase)
        assertEquals(BubbleChatMessage(BubbleMessageRole.ANSWER, "Listo"), controller.state.value.messages.last())
    }

    @Test
    fun `polling gives up after the retry budget`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        repeat(BubbleChatController.MAX_POLL_FAILURES) {
            fake.phoneTurnPollHandlers.addLast { _, _ -> throw IOException("pc off") }
        }

        controller.send("hola")
        advanceUntilIdle()

        assertEquals(BubbleChatController.MAX_POLL_FAILURES, fake.phoneTurnPolls.size)
        assertEquals(BubbleChatPhase.FAILED, controller.state.value.phase)
        assertEquals(
            BubbleChatMessage(BubbleMessageRole.ERROR, BubbleChatController.MESSAGE_POLL_FAILED),
            controller.state.value.messages.last(),
        )
        assertTrue(controller.state.value.canRetry)
    }

    @Test
    fun `close cancels polling and resume follows the same turn`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        val firstPoll = CompletableDeferred<Unit>()
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            firstPoll.await()
            turn(status = PhoneAgentTurnStatus.RUNNING)
        }
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("hola")
        runCurrent()
        assertEquals(1, fake.phoneTurnPolls.size)

        controller.close()
        runCurrent()
        assertEquals(BubbleChatPhase.IDLE, controller.state.value.phase)
        assertEquals(1, fake.phoneTurnPolls.size)

        firstPoll.complete(Unit)
        advanceUntilIdle()
        assertEquals("closed polling must not ask again", 1, fake.phoneTurnPolls.size)

        controller.resume()
        advanceUntilIdle()

        assertEquals(2, fake.phoneTurnPolls.size)
        assertEquals(BubbleChatPhase.DONE, controller.state.value.phase)
        assertEquals(BubbleChatMessage(BubbleMessageRole.ANSWER, "Listo"), controller.state.value.messages.last())
    }

    @Test
    fun `blank text is ignored and never reaches the client`() = runTest {
        val controller = controller()

        controller.send("   ")
        advanceUntilIdle()

        assertTrue(fake.startedPhoneTurns.isEmpty())
        assertEquals(BubbleChatPhase.IDLE, controller.state.value.phase)
        assertTrue(controller.state.value.messages.isEmpty())
    }

    @Test
    fun `a second send while busy is ignored`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("uno")
        runCurrent()
        controller.send("dos")
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("uno"), fake.startedPhoneTurns)
    }

    @Test
    fun `retry resends the last request`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Unavailable(PhoneAgentTurnStartResult.MESSAGE_UNAVAILABLE)
        )
        controller.send("revisa mi correo")
        advanceUntilIdle()
        assertTrue(controller.state.value.canRetry)

        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Tienes 2 correos.")
        }

        controller.retry()
        advanceUntilIdle()

        assertEquals(listOf("revisa mi correo", "revisa mi correo"), fake.startedPhoneTurns)
        assertEquals(BubbleChatPhase.DONE, controller.state.value.phase)
        assertEquals(
            BubbleChatMessage(BubbleMessageRole.ANSWER, "Tienes 2 correos."),
            controller.state.value.messages.last(),
        )
    }

    @Test
    fun `a retry is ignored while a turn is running`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("uno")
        runCurrent()
        controller.retry()
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf("uno"), fake.startedPhoneTurns)
    }

    // --- owner-request approval binding (phone-bubble, T18) ---------------

    @Test
    fun `a successful post registers the turn until it finishes`() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("hola")
        runCurrent()
        assertTrue(OwnerTurnRegistry.isActive(TURN_ID))

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))
    }

    @Test
    fun `a failed turn unregisters the owner turn`() = runTest {
        val controller = controller()
        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(status = PhoneAgentTurnStatus.FAILED, error = "agent failed")
        }

        controller.send("hola")
        runCurrent()
        assertTrue(OwnerTurnRegistry.isActive(TURN_ID))

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))
    }

    @Test
    fun `a cancelled turn unregisters the owner turn`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            turn(status = PhoneAgentTurnStatus.CANCELLED)
        }

        controller.send("hola")
        advanceUntilIdle()

        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))
    }

    @Test
    fun `close unregisters the turn and resume registers it again`() = runTest {
        val controller = controller()
        val firstPoll = CompletableDeferred<Unit>()
        val secondPoll = CompletableDeferred<Unit>()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            firstPoll.await()
            turn(status = PhoneAgentTurnStatus.RUNNING)
        }
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            secondPoll.await()
            turn(status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.send("hola")
        runCurrent()
        assertTrue(OwnerTurnRegistry.isActive(TURN_ID))

        controller.close()
        runCurrent()
        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))

        controller.resume()
        runCurrent()
        assertTrue(OwnerTurnRegistry.isActive(TURN_ID))

        secondPoll.complete(Unit)
        advanceUntilIdle()
        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))
    }

    @Test
    fun `a new turn removes the previous turn id`() = runTest {
        val controller = controller()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED))
        )
        repeat(BubbleChatController.MAX_POLL_FAILURES) {
            fake.phoneTurnPollHandlers.addLast { _, _ -> throw IOException("pc off") }
        }

        controller.send("hola")
        advanceUntilIdle()
        assertEquals(BubbleChatPhase.FAILED, controller.state.value.phase)
        assertTrue(OwnerTurnRegistry.isActive(TURN_ID))

        val gate = CompletableDeferred<Unit>()
        fake.phoneTurnStartResults.addLast(
            PhoneAgentTurnStartResult.Started(
                turn(id = NEXT_TURN_ID, status = PhoneAgentTurnStatus.QUEUED)
            )
        )
        fake.phoneTurnPollHandlers.addLast { _, _ ->
            gate.await()
            turn(id = NEXT_TURN_ID, status = PhoneAgentTurnStatus.DONE, answer = "Listo")
        }

        controller.retry()
        runCurrent()
        assertFalse(OwnerTurnRegistry.isActive(TURN_ID))
        assertTrue(OwnerTurnRegistry.isActive(NEXT_TURN_ID))

        gate.complete(Unit)
        advanceUntilIdle()
        assertFalse(OwnerTurnRegistry.isActive(NEXT_TURN_ID))
    }

    @Test
    fun `an external finished turn renders the request, steps and answer`() = runTest {
        val controller = controller()
        controller.showExternalTurn(
            turn(
                status = PhoneAgentTurnStatus.DONE,
                steps = listOf(step("action", "Abrió Messenger")),
                answer = "Listo",
            ),
            request = "envíale el mensaje",
        )

        val state = controller.state.value
        assertEquals(BubbleChatPhase.DONE, state.phase)
        assertEquals(
            listOf(BubbleMessageRole.OWNER, BubbleMessageRole.STEP, BubbleMessageRole.ANSWER),
            state.messages.map { it.role },
        )
        assertEquals("Listo", state.messages.last().text)
    }

    @Test
    fun `an external failure without a turn shows the interaction error`() = runTest {
        val controller = controller()
        controller.showExternalResult(
            request = "abre la conversación",
            answer = "",
            failure = "El agente no pudo entrar.",
        )

        val state = controller.state.value
        assertEquals(BubbleChatPhase.FAILED, state.phase)
        assertTrue(
            state.messages.any {
                it.role == BubbleMessageRole.ERROR && it.text == "El agente no pudo entrar."
            },
        )
    }

    @Test
    fun `offline AI fallback answers dictated or typed request when PC is unreachable`() = runTest {
        var offlinePrompt: String? = null
        val controller = BubbleChatController(
            clientSource = FakeClientSource(fake),
            scope = this,
            pollWaitSeconds = 25,
            retryDelayMillis = 2_000L,
            isOfflineAiReady = { true },
            offlineResponder = { prompt ->
                offlinePrompt = prompt
                "Tienes un mensaje reciente de Ana preguntando por las 7."
            },
        )
        fake.phoneTurnStartResults.addLast(PhoneAgentTurnStartResult.Failure())

        controller.send("¿Quién me escribió?")
        advanceUntilIdle()

        assertEquals("¿Quién me escribió?", offlinePrompt)
        val state = controller.state.value
        assertEquals(BubbleChatPhase.DONE, state.phase)
        assertFalse(state.canRetry)
        assertEquals(
            listOf(
                BubbleChatMessage(BubbleMessageRole.OWNER, "¿Quién me escribió?"),
                BubbleChatMessage(BubbleMessageRole.STEP, BubbleChatController.MESSAGE_OFFLINE_FALLBACK),
                BubbleChatMessage(
                    BubbleMessageRole.ANSWER,
                    "Tienes un mensaje reciente de Ana preguntando por las 7.",
                ),
            ),
            state.messages,
        )
    }

    @Test
    fun `offline AI fallback is skipped on server Invalid and falls back to error when local AI returns null`() = runTest {
        var invoked = false
        val invalidController = BubbleChatController(
            clientSource = FakeClientSource(fake),
            scope = this,
            isOfflineAiReady = { true },
            offlineResponder = {
                invoked = true
                "No debe correr"
            },
        )
        fake.phoneTurnStartResults.addLast(PhoneAgentTurnStartResult.Invalid())
        invalidController.send("hola")
        advanceUntilIdle()
        assertFalse(invoked)
        assertEquals(BubbleChatPhase.FAILED, invalidController.state.value.phase)

        fake.phoneTurnStartResults.addLast(PhoneAgentTurnStartResult.Failure(networkError = false))
        invalidController.send("hola con error 401")
        advanceUntilIdle()
        assertFalse(invoked)
        assertEquals(BubbleChatPhase.FAILED, invalidController.state.value.phase)

        val nullLocalController = BubbleChatController(
            clientSource = FakeClientSource(fake),
            scope = this,
            isOfflineAiReady = { true },
            offlineResponder = { null },
        )
        fake.phoneTurnStartResults.addLast(PhoneAgentTurnStartResult.Failure())
        nullLocalController.send("hola offline")
        advanceUntilIdle()
        assertEquals(BubbleChatPhase.FAILED, nullLocalController.state.value.phase)
        assertTrue(nullLocalController.state.value.canRetry)
    }

    @Test
    fun `persists shared memory across online PC and offline turns and handles new conversation boundary`() = runTest {
        val dir = Files.createTempDirectory("idupi-bubble-memory-test").toFile()
        try {
            val file = File(dir, "state.json")
            var clock = 10_000L
            var seq = 0
            val repo = PhoneMemoryRepository(
                storageFile = file,
                nowMillis = { clock.also { clock += 1_000L } },
                idGenerator = { "id${++seq}" },
            )
            val controller = BubbleChatController(
                clientSource = FakeClientSource(fake),
                scope = this,
                isOfflineAiReady = { true },
                offlineResponder = { "Respuesta local sobre tu Suzuki." },
                memoryRepository = repo,
            )

            // Explicit memory save runs locally without touching the PC server.
            controller.send("Recuerda que mi auto es un Suzuki Celerio 2023")
            advanceUntilIdle()
            assertTrue(fake.startedPhoneTurns.isEmpty())
            assertEquals(BubbleChatPhase.DONE, controller.state.value.phase)
            assertTrue(controller.state.value.messages.last().text.contains("Guardado en memoria"))

            // Online PC turn receives conversationId + relevant memoryContext and records SOURCE_PC.
            val conv1 = repo.conversationId()
            fake.phoneTurnStartResults.addLast(
                PhoneAgentTurnStartResult.Started(
                    turn(status = PhoneAgentTurnStatus.QUEUED, text = "Dame consejos de mantención para mi auto"),
                ),
            )
            fake.phoneTurnPollHandlers.addLast { _, _ ->
                turn(
                    status = PhoneAgentTurnStatus.DONE,
                    text = "Dame consejos de mantención para mi auto",
                    answer = "Para tu Suzuki Celerio 2023 revisa aceite y neumáticos.",
                )
            }
            controller.send("Dame consejos de mantención para mi auto")
            advanceUntilIdle()
            assertEquals(conv1, fake.lastPhoneTurnConversationId)
            assertTrue(fake.lastPhoneTurnMemoryContext?.contains("Suzuki Celerio 2023") == true)
            assertEquals(ConversationTurn.SOURCE_PC, repo.snapshot().conversation.turns.last().source)

            // Offline fallback records SOURCE_OFFLINE into the same conversation.
            fake.phoneTurnStartResults.addLast(PhoneAgentTurnStartResult.Failure())
            controller.send("Dame un poema del Suzuki")
            advanceUntilIdle()
            assertEquals(2, repo.snapshot().conversation.turns.size)
            assertEquals(ConversationTurn.SOURCE_OFFLINE, repo.snapshot().conversation.turns.last().source)

            // A fresh controller restores persisted turns on restart.
            val restarted = BubbleChatController(
                clientSource = FakeClientSource(fake),
                scope = this,
                memoryRepository = PhoneMemoryRepository(file),
            )
            assertEquals(4, restarted.state.value.messages.size)
            assertEquals("Respuesta local sobre tu Suzuki.", restarted.state.value.messages.last().text)

            // Starting a new conversation clears messages & rotates conversationId off Main, keeping memory.
            controller.startNewConversation()
            advanceUntilIdle()
            assertTrue(controller.state.value.messages.isEmpty())
            assertNotEquals(conv1, repo.conversationId())
            controller.send("¿Qué recuerdas de mi auto?")
            advanceUntilIdle()
            assertTrue(controller.state.value.messages.last().text.contains("Suzuki Celerio 2023"))

            // Unmatched recall query reports "No encontré" instead of dumping unrelated memories.
            controller.send("¿Qué recuerdas de planeta marte?")
            advanceUntilIdle()
            assertTrue(controller.state.value.messages.last().text.contains("No encontré recuerdos"))

            // PC agent MEMORIA: line is stripped from visible bubble reply and saved into persistent phone memory.
            fake.phoneTurnStartResults.addLast(
                PhoneAgentTurnStartResult.Started(turn(status = PhoneAgentTurnStatus.QUEUED, text = "Me cambié a un taller nuevo")),
            )
            fake.phoneTurnPollHandlers.addLast { _, _ ->
                turn(
                    status = PhoneAgentTurnStatus.DONE,
                    text = "Me cambié a un taller nuevo",
                    answer = "Anotado para tus próximas mantenciones.\nMEMORIA: Su taller favorito queda en Providencia",
                )
            }
            controller.send("Me cambié a un taller nuevo")
            advanceUntilIdle()
            val lastBubble = controller.state.value.messages.last().text
            assertEquals("Anotado para tus próximas mantenciones.", lastBubble)
            assertFalse(lastBubble.contains("MEMORIA:"))
            assertTrue(repo.recallMemories("Providencia").isNotEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    private companion object {
        const val TURN_ID = "pat-1a2b3c4d5e6f"
        const val NEXT_TURN_ID = "pat-2b3c4d5e6f01"
    }
}
