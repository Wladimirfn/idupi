package com.idupi.app.viewmodel

import androidx.compose.ui.graphics.ImageBitmap
import com.idupi.app.MainDispatcherRule
import com.idupi.app.FakeClientSource
import com.idupi.app.FakeIduPiClient
import com.idupi.app.domain.model.KeyPress
import com.idupi.app.domain.model.ScreenFrameMeta
import com.idupi.app.domain.model.ScreenInputEvent
import com.idupi.app.domain.model.ScreenMonitor
import com.idupi.app.domain.model.ScreenRemoteConfig
import com.idupi.app.domain.model.ScreenTileRef
import com.idupi.app.domain.model.ScreenWireMessage
import com.idupi.app.domain.model.SpecialKey
import com.idupi.app.domain.model.keyboardDiffs
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * The two non-negotiable pacing rules of the remote screen live here, not in
 * the UI: ACK AFTER RENDERING (the server captures nothing until we confirm),
 * and requesting the stream at our viewport size.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteScreenViewModelTest {

    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    /** Runs the decode inline so the virtual-time tests stay deterministic. */
    private val inline: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.Unconfined

    private val primaryMonitor = ScreenMonitor(
        id = 0, name = "\\\\.\\DISPLAY2", primary = true, x = 0, y = 0, width = 1920, height = 1080
    )

    private fun frame(id: Int) = ScreenWireMessage.Frame(
        meta = com.idupi.app.domain.model.ScreenFrameMeta(id = id, w = 800, h = 450),
        jpeg = byteArrayOf(1, 2, 3)
    )

    private val stubBitmap = object : ImageBitmap {
        override val width get() = 8
        override val height get() = 4
        override val config: androidx.compose.ui.graphics.ImageBitmapConfig =
            androidx.compose.ui.graphics.ImageBitmapConfig.Argb8888
        override val hasAlpha: Boolean = false
        override val colorSpace: androidx.compose.ui.graphics.colorspace.ColorSpace =
            androidx.compose.ui.graphics.colorspace.ColorSpaces.Srgb
        override fun prepareToDraw() {}
        override fun readPixels(
            buffer: IntArray, startX: Int, startY: Int, width: Int, height: Int,
            bufferOffset: Int, stride: Int
        ) {}
    }

    @Test
    fun `acks each frame only AFTER decoding it`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        fake.screenFramesToEmit = listOf(frame(1))
        val events = mutableListOf<String>()
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { events.add("decode"); stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        // Decode happened exactly once, and the ack carries the rendered frame's id.
        assertEquals(listOf("decode"), events)
        assertEquals(1, fake.screenAcks.size)
        val ack = fake.screenAcks.single()
        assertEquals(1, ack.frameId)
        assertEquals(800, ack.frameViewportW)
        assertEquals(3, ack.bytes)
        assertTrue("renderMs must be measured, got ${ack.renderMs}", ack.renderMs >= 0)
        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `quality choice reaches the server live and rides a restart`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        fake.screenFramesToEmit = listOf(frame(1))
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        // Mid-stream switch: recorded against the LIVE session id.
        viewModel.setScreenQuality("alta")
        advanceUntilIdle()
        assertEquals(1, fake.screenQualityChanges.size)
        assertEquals("alta", fake.screenQualityChanges.single().second)
        // Against the LIVE session, not a stale one.
        assertEquals(fake.lastScreenStreamRequest?.sid, fake.screenQualityChanges.single().first)
        assertEquals("alta", viewModel.uiState.value.selectedQuality)

        // The choice survives a stream restart (rotation does this): the new
        // request carries the pinned preset instead of falling back to 55.
        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()
        assertEquals("alta", fake.lastScreenStreamRequest?.quality)

        assertNull(viewModel.uiState.value.error)
    }

    @Test
    fun `the stream is requested at the given viewport`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 1080, viewportH = 607)
        advanceUntilIdle()

        val request = requireNotNull(fake.lastScreenStreamRequest)
        assertEquals(1080, request.viewportW)
        assertEquals(607, request.viewportH)
        assertEquals(0, request.monitor) // primary selected by default
    }

    @Test
    fun `refreshMonitors selects the primary monitor`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(
            ScreenMonitor(id = 1, name = "left", x = -1920, y = 0, width = 1920, height = 1080),
            primaryMonitor
        )
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap }
        )

        viewModel.refreshMonitors()
        advanceUntilIdle()

        assertEquals(0, viewModel.uiState.value.selectedMonitorId)
    }

    /**
     * This used to assert the opposite -- that a frame which failed to decode
     * was never acknowledged -- and its own comment named the consequence:
     * "the server would eventually time this stream out". It did. After 1996
     * good frames one failed, the acknowledgement never went out, and because
     * the stream is paced by acknowledgements alone there was nothing left to
     * wake it: the picture froze until the socket gave up thirty seconds later.
     *
     * Acknowledging a frame we could not show costs one frame of picture. Not
     * acknowledging it costs the session. The screen keeps showing the last
     * good frame for one extra beat, which nobody perceives.
     */
    @Test
    fun `a frame that fails to decode is still acked so the stream survives`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        fake.screenFramesToEmit = listOf(frame(5))
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { null } // decoder fails
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        assertEquals(1, fake.screenAcks.size)
        assertEquals(5, fake.screenAcks.single().frameId)
        // Acked, but never shown: the undecodable frame must not become the
        // picture, and it must not be counted as one that was rendered.
        assertEquals(null, viewModel.uiState.value.currentFrame)
        assertEquals(0L, viewModel.uiState.value.frameCount)
    }

    @Test
    fun `a failed ack is retried until it lands, or the stream dies with it`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        // First frame: its ack fails twice before landing. Second frame: clean.
        // If the ViewModel gave up after one attempt, neither would be acked and
        // the ack-paced server would go silent until the socket timeout killed
        // the session -- the exact freeze seen live after ~a minute of streaming.
        fake.failNextAcks = 2
        fake.screenFramesToEmit = listOf(frame(1), frame(2))
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        // Acks ride their own coroutines now, so a retried one may land after
        // a later frame's: what matters is that every frame is acked.
        assertEquals(2, fake.screenAcks.size)
        assertEquals(listOf(1, 2), fake.screenAcks.map { it.frameId }.sorted())
    }

    /**
     * The phone used to await each ack POST inside the frame loop, so the
     * stream could never present faster than 1/(decode + ack round trip) --
     * ~12fps at 70-80ms of RTT whatever the bandwidth. A slow ack must not
     * hold the next frame back.
     */
    @Test
    fun `a slow ack never holds back the next frame`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        fake.screenFramesToEmit = listOf(frame(1), frame(2), frame(3))
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        fake.screenAckGate = gate // every ack hangs until we open it
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        // runCurrent, not advanceUntilIdle: stay inside the short window the
        // ViewModel gives pending acks once the (fake) stream closes.
        runCurrent()

        // All three frames were shown while no ack had landed.
        assertEquals(3L, viewModel.uiState.value.frameCount)
        assertEquals(0, fake.screenAcks.size)
        assertEquals("no ack has landed yet", -1L, viewModel.uiState.value.lastAckMs)

        gate.complete(Unit)
        runCurrent()
        assertEquals(listOf(1, 2, 3), fake.screenAcks.map { it.frameId }.sorted())
        assertTrue(
            "the ack round trip must be measured once one lands, got ${viewModel.uiState.value.lastAckMs}",
            viewModel.uiState.value.lastAckMs >= 0,
        )
    }

    @Test
    fun `decode runs off the thread that collects the stream`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        fake.screenFramesToEmit = listOf(frame(1))
        val decodedOn = kotlinx.coroutines.CompletableDeferred<Thread>()
        val viewModel = RemoteScreenViewModel(
            workDispatcher = kotlinx.coroutines.Dispatchers.Default,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { decodedOn.complete(Thread.currentThread()); stubBitmap }
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()

        val callerThread = Thread.currentThread()
        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        // A real thread does the decode, so wait in real time, not virtual.
        val thread = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            kotlinx.coroutines.withTimeout(5_000) { decodedOn.await() }
        }
        assertTrue("decode must not run on the collecting thread", thread !== callerThread)
    }

    @Test
    fun `input is not sent while the server has it disabled`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = false)
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendInput(ScreenInputEvent(type = "move", monitor = 0, x = 0.5, y = 0.5))
        advanceUntilIdle()

        // Seeing the screen must not silently mean moving it: without opt-in
        // the ViewModel is the second gate, behind the server's own 403.
        assertEquals(0, fake.screenInputs.size)
    }

    @Test
    fun `input flows once the server opted in`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = true)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendInput(ScreenInputEvent(type = "move", monitor = 0, x = 0.25, y = 0.75))
        advanceUntilIdle()

        assertEquals(1, fake.screenInputs.size)
        assertEquals(0.25, fake.screenInputs.first().x)
    }

    @Test
    fun `keystrokes are gated like the mouse while input is disabled`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = false)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendKey(KeyPress.char('a'))
        advanceUntilIdle()

        // A keyboard is a MORE loaded gun than a pointer: the same second
        // gate must hold it back.
        assertEquals(0, fake.screenInputs.size)
    }

    @Test
    fun `a keystroke travels the moment it is pressed, one wire event per key`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = true)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        val presses = keyboardDiffs("", "hi\n")
        presses.forEach { viewModel.sendKey(it) }
        advanceUntilIdle()

        assertEquals(3, fake.screenInputs.size)
        assertEquals("keychar", fake.screenInputs[0].type)
        assertEquals('h'.code, fake.screenInputs[0].code)
        assertEquals("keychar", fake.screenInputs[1].type)
        assertEquals('i'.code, fake.screenInputs[1].code)
        // Control keys ride virtual keys, not unicode.
        assertEquals("keyvk", fake.screenInputs[2].type)
        assertEquals(SpecialKey.ENTER.vk, fake.screenInputs[2].code)
    }

    /**
     * Bug-1 fix (Aug 28): a paste of N chars must travel in the ORDER the
     * UI produced them. The old `presses.forEach { sendKey }` fired N
     * concurrent coroutines that raced through the Go helper's stdin pipe,
     * and the OS received the chars interleaved. sendKeys drains the list
     * in one coroutine, awaiting each round-trip before the next, so the
     * wire order is exactly the list order.
     */
    @Test
    fun `a paste travels the chars in order, not interleaved`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = true)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        val paste = "pluging para opencode"
        val presses = keyboardDiffs("", paste)
        viewModel.sendKeys(presses)
        advanceUntilIdle()

        assertEquals(paste.length, fake.screenInputs.size)
        // Every event must be a keychar with the expected UTF-16 unit,
        // in the original order. A single out-of-order char would prove
        // the race is back.
        for (i in paste.indices) {
            val expected = paste[i]
            val event = fake.screenInputs[i]
            assertEquals("keychar", event.type)
            assertEquals("char[$i] = '${expected}'", expected.code, event.code)
        }
    }

    /**
     * Bug-1 fix: a single-press list short-circuits to the realtime path
     * (sendKey), so an isolated keycap tap still goes out on its own
     * coroutine without the 3ms inter-press delay.
     */
    @Test
    fun `a single-key list takes the realtime path`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = true)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendKeys(listOf(KeyPress.char('a')))
        advanceUntilIdle()

        assertEquals(1, fake.screenInputs.size)
        assertEquals("keychar", fake.screenInputs.single().type)
        assertEquals('a'.code, fake.screenInputs.single().code)
    }

    /**
     * Bug-1 fix: a burst of presses is dropped as a whole when input is
     * disabled (the second gate). The local echo is still updated so the
     * user sees what they typed even though the server never received it.
     */
    @Test
    fun `a paste is dropped as a whole while input is disabled`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = false)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendKeys(keyboardDiffs("", "abc"))
        advanceUntilIdle()

        assertEquals(0, fake.screenInputs.size)
        // Echo still reflects the burst: the user sees the chars they
        // pressed even if the server dropped them.
        assertEquals("abc", viewModel.uiState.value.keyboardPreview)
    }

    /**
     * Bug-2 fix (Aug 28): a Ctrl+C chord sends three wire events in this
     * exact order: keydown VK_CONTROL, keychar 'c', keyup VK_CONTROL.
     * Without the hold, the OS shortcut silently fails. sendKeys preserves
     * the order through one coroutine.
     */
    @Test
    fun `a Ctrl+C chord is keydown char then keyup in order`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenConfigToReturn = ScreenRemoteConfig(remoteInputEnabled = true)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshConfig()
        advanceUntilIdle()

        viewModel.sendKeys(
            listOf(
                KeyPress.down(0x11),   // VK_CONTROL
                KeyPress.char('c'),
                KeyPress.up(0x11),     // VK_CONTROL release
            )
        )
        advanceUntilIdle()

        assertEquals(3, fake.screenInputs.size)
        // Order matters: down, char, up.
        assertEquals("keydown", fake.screenInputs[0].type)
        assertEquals(0x11, fake.screenInputs[0].code)
        assertEquals("keychar", fake.screenInputs[1].type)
        assertEquals('c'.code, fake.screenInputs[1].code)
        assertEquals("keyup", fake.screenInputs[2].type)
        assertEquals(0x11, fake.screenInputs[2].code)
        // The preview bar should grow by ONE char ('c'), not by the
        // modifier down/up -- half-events are scaffolding only.
        assertEquals("c", viewModel.uiState.value.keyboardPreview)
    }

    // --- dirty tiles (hito 8): compositing on the cached frame ---

    @Test
    fun `a quality_changed control surfaces the active preset`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenFramesToEmit = listOf(
            keyframe(1),
            ScreenWireMessage.Control(
                """{"type":"quality_changed","name":"baja","scale":0.4,"jpegQuality":40,"maxFps":10}"""
                    .encodeToByteArray(),
            ),
        )
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()
        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        assertEquals("baja", viewModel.uiState.value.activeQuality)
        // The frame itself was still rendered and acked normally.
        assertEquals(stubBitmap, viewModel.uiState.value.currentFrame)
        assertEquals(listOf(1), fake.screenAcks.map { it.frameId })
    }

    @Test
    fun `starting with auto quality requests the ladder over the wire`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenMonitorsToReturn = listOf(primaryMonitor)
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { stubBitmap },
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()
        viewModel.startStreaming(viewportW = 800, viewportH = 450, quality = "auto")
        advanceUntilIdle()

        assertEquals("auto", requireNotNull(fake.lastScreenStreamRequest).quality)
    }

    private fun keyframe(id: Int) = ScreenWireMessage.Frame(
        meta = ScreenFrameMeta(id = id, w = 800, h = 450),
        jpeg = byteArrayOf(0x11)
    )

    @Test
    fun `a tile frame is decoded and composited onto the cached keyframe`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenFramesToEmit = listOf(
            keyframe(1),
            ScreenWireMessage.Frame(
                meta = ScreenFrameMeta(
                    id = 2, w = 800, h = 450, type = "tiles", tw = 64, th = 64,
                    tiles = listOf(ScreenTileRef(i = 5, len = 3)),
                ),
                jpeg = byteArrayOf(0x22, 0x22, 0x22),
            ),
        )
        val decoded = mutableListOf<ByteArray>()
        val compositions = mutableListOf<Pair<ImageBitmap, List<Triple<ImageBitmap, Int, Int>>>>()
        val composed = stubBitmap
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { bytes -> decoded.add(bytes); stubBitmap },
            compositeTiles = { base, tiles -> compositions.add(base to tiles); composed },
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()
        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        // Keyframe decoded whole; the tile chunk decoded separately.
        assertEquals(2, decoded.size)
        assertTrue(decoded[1].contentEquals(byteArrayOf(0x22, 0x22, 0x22)))
        // Compositing received the cached keyframe as base and the tile at
        // tile 5's rectangle: cols=ceil(800/64)=13, so index 5 sits at
        // col 5, row 0 -> x=320, y=0.
        assertEquals(1, compositions.size)
        val (base, tiles) = compositions.single()
        assertEquals(stubBitmap, base)
        assertEquals(Triple(stubBitmap, 320, 0), tiles.single())
        assertEquals(composed, viewModel.uiState.value.currentFrame)
        // Both frames were acknowledged: the pacing loop keeps turning.
        assertEquals(listOf(1, 2), fake.screenAcks.map { it.frameId })
    }

    @Test
    fun `an empty tile set keeps the picture alive without touching it`() = runTest {
        val fake = FakeIduPiClient()
        fake.screenFramesToEmit = listOf(
            keyframe(1),
            ScreenWireMessage.Frame(
                meta = ScreenFrameMeta(id = 2, w = 800, h = 450, type = "tiles", tw = 64, th = 64),
                jpeg = ByteArray(0),
            ),
        )
        var decodes = 0
        val viewModel = RemoteScreenViewModel(workDispatcher = inline,
            clientSource = FakeClientSource(fake),
            decodeJpeg = { decodes++; stubBitmap },
        )
        viewModel.refreshMonitors()
        advanceUntilIdle()
        viewModel.startStreaming(viewportW = 800, viewportH = 450)
        advanceUntilIdle()

        // Only the keyframe was ever decoded; nothing changed on screen.
        assertEquals(1, decodes)
        assertEquals(stubBitmap, viewModel.uiState.value.currentFrame)
        // But the ack still flowed: this is what keeps a static desktop's
        // pacing loop from stalling.
        assertEquals(listOf(1, 2), fake.screenAcks.map { it.frameId })
    }
}
