package com.idupi.app.domain.model

/**
 * One decoded event of the text follow stream
 * (`GET /api/v1/pty/{id}/text`, round 2). The server already strips ANSI/OSC
 * sequences and normalizes CR/LF, so [lines] are plain UTF-8 text.
 *
 * - [Tail]: the last <= 200 complete lines, sent once on connect.
 * - [Lines]: new complete lines, batched by the server.
 * - [Exit]: the child exited; the stream ends after it.
 */
sealed interface PtyTextEvent {
    data class Tail(val lines: List<String>) : PtyTextEvent
    data class Lines(val lines: List<String>) : PtyTextEvent
    data class Exit(val exitCode: Int?) : PtyTextEvent
}
