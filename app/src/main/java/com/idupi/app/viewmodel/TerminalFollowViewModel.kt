package com.idupi.app.viewmodel

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.idupi.app.data.IduPiClientProvider
import com.idupi.app.domain.model.PtyTextEvent
import com.idupi.app.domain.repository.IduPiClientSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One chat-style follow view's rendered state. */
data class TerminalFollowState(
    val lines: List<String> = emptyList(),
    val connected: Boolean = true,
    val exited: Boolean = false,
    val exitCode: Int? = null,
    val error: String? = null,
)

/**
 * Read-only "follow" view of one PTY (round 2): streams
 * `GET /api/v1/pty/{id}/text` (already ANSI-stripped and CR/LF-normalized) and
 * posts owner input back through `POST /api/v1/pty/{id}/input`.
 *
 * The stream is plain text, so the screen renders monospace lines and scrolls;
 * unlike [PtyTerminalViewModel]'s raw VT bytes there is no xterm involved. The
 * full xterm view remains reachable from the screen with the same id.
 */
class TerminalFollowViewModel(
    private val clientSource: IduPiClientSource = IduPiClientProvider,
) : ViewModel() {

    private val client get() = clientSource.client

    private val _state = MutableStateFlow(TerminalFollowState())
    val state: StateFlow<TerminalFollowState> = _state.asStateFlow()

    private var terminalId: String? = null
    private var streamJob: Job? = null
    private var senderJob: Job? = null

    /** One sequential sender so a quick second line never cancels the first. */
    private val inputChannel = Channel<String>(Channel.UNLIMITED)

    /** Starts following [id]; re-entering the same id keeps the live stream. */
    fun prepare(id: String) {
        if (terminalId == id && streamJob?.isActive == true) return
        streamJob?.cancel()
        senderJob?.cancel()
        while (inputChannel.tryReceive().isSuccess) {
            // Stale composer lines must not reach the next terminal.
        }
        terminalId = id
        _state.value = TerminalFollowState()
        streamJob = viewModelScope.launch { runStream(id) }
        senderJob = viewModelScope.launch { runSender(id) }
    }

    /** Leaves the screen without touching the PC-side terminal. */
    fun detach() {
        streamJob?.cancel()
        streamJob = null
        senderJob?.cancel()
        senderJob = null
        while (inputChannel.tryReceive().isSuccess) {
            // No screen is draining; drop queued lines.
        }
        terminalId = null
    }

    /**
     * Queues one line; the single sender posts it with a trailing `\r`, which
     * is what the server's input route expects for a shell/CLI. Blank input is
     * ignored.
     */
    fun send(text: String) {
        if (terminalId == null) return
        val body = text.trimEnd('\n', '\r')
        if (body.isBlank()) return
        inputChannel.trySend(body)
    }

    private suspend fun runSender(id: String) {
        for (body in inputChannel) {
            try {
                client.ptyInput(id, body + "\r")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "follow input failed: ${e.javaClass.simpleName}")
                _state.update { it.copy(error = INPUT_FAILED) }
            }
        }
    }

    private suspend fun runStream(id: String) {
        try {
            client.ptyTextStream(id).collect { event ->
                when (event) {
                    is PtyTextEvent.Tail -> _state.update {
                        it.copy(lines = event.lines.takeLast(MAX_STATE_LINES), connected = true)
                    }
                    is PtyTextEvent.Lines -> _state.update {
                        it.copy(
                            lines = (it.lines + event.lines).takeLast(MAX_STATE_LINES),
                            connected = true,
                        )
                    }
                    is PtyTextEvent.Exit -> _state.update {
                        it.copy(exited = true, exitCode = event.exitCode, connected = false)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "follow stream ended: ${e.javaClass.simpleName}")
            _state.update { it.copy(connected = false, error = STREAM_FAILED) }
        }
    }

    private companion object {
        const val TAG = "TerminalFollowVM"

        /** Bound the in-memory scrollback; the server only sends <= 200 on connect. */
        const val MAX_STATE_LINES = 4_000

        const val STREAM_FAILED = "Se cortó la conexión con la terminal."
        const val INPUT_FAILED = "No se pudo enviar el texto a la terminal."
    }
}
