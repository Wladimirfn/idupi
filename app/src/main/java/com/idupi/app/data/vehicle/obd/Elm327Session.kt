package com.idupi.app.data.vehicle.obd

import kotlinx.coroutines.delay

/** Timeouts from the ELM327 flow (A2). */
internal object Elm327Timings {
    const val RESET_TIMEOUT_MS = 4_000L
    const val INIT_TIMEOUT_MS = 2_000L
    const val PROBE_TIMEOUT_MS = 10_000L
    const val PID_TIMEOUT_MS = 2_000L
    const val DRAIN_TIMEOUT_MS = 15L
    const val RESYNC_SILENCE_MS = 150L
    const val RESYNC_MAX_WAIT_MS = 1_500L
    const val MAX_PROBE_EXTENSIONS = 3
}

/** Parsed ELM reply: cleaned text, hex payload and the two sentinel flags. */
internal data class ParsedElmReply(
    val text: String,
    val bytes: List<Int>,
    val noData: Boolean,
    val failure: Boolean,
)

/**
 * ELM327 reply parser (pure). Strips the command echo, spaces, `>` prompts and
 * `SEARCHING...`/`BUS INIT` lines; reassembles `0:`/`1:` ISO-TP frames; and
 * flags `NO DATA`, `?` and `ERROR`.
 */
internal object Elm327Parser {

    private val searching = Regex("(?i)SEARCHING\\.*")
    private val busInit = Regex("(?i)BUS INIT[^\\r\\n]*")
    private val hexByte = Regex("[0-9A-Fa-f]{2}")
    private val framePrefix = Regex("^\\d+\\s*:\\s*")

    fun parse(raw: String, echoCommand: String? = null): ParsedElmReply {
        val echoKey = echoCommand?.replace(" ", "")?.uppercase()
        val lines = raw.replace('\r', '\n')
            .split('\n')
            .mapNotNull { rawLine ->
                var line = rawLine.replace(">", "").trim()
                if (line.isEmpty()) return@mapNotNull null
                if (echoKey != null && line.replace(" ", "").uppercase() == echoKey) {
                    return@mapNotNull null
                }
                line = line.replace(searching, " ")
                line = line.replace(busInit, " ")
                line = line.trim()
                line.takeIf { it.isNotEmpty() }
            }

        val text = lines.joinToString("\n")
        val noData = text.contains("NO DATA", ignoreCase = true)
        val failure = lines.any { line ->
            line == "?" ||
                line.startsWith("ERROR", ignoreCase = true) ||
                line.contains("UNABLE TO CONNECT", ignoreCase = true)
        }

        val bytes = mutableListOf<Int>()
        lines.forEach { line ->
            val body = line.replace(framePrefix, "")
            val tokens = body.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (tokens.isNotEmpty() && tokens.all { hexByte.matches(it) }) {
                tokens.forEach { bytes += it.toInt(16) }
            }
        }

        return ParsedElmReply(text = text, bytes = bytes, noData = noData, failure = failure)
    }

    /** First data bytes after the `41 <pid>` header, or null when absent. */
    fun dataAfterHeader(bytes: List<Int>, pid: Int): List<Int>? {
        var index = 0
        while (index + 1 < bytes.size) {
            if (bytes[index] == 0x41 && bytes[index + 1] == pid) {
                return bytes.drop(index + 2)
            }
            index++
        }
        return null
    }
}

/**
 * ELM327 session over a link: AT init, the 0100 probe, supported-PID pages,
 * protocol/voltage reads, PID queries and the silence+ATI resync. Pure Kotlin;
 * the repository supplies a [ObdLink] and JVM tests a fake one.
 */
class Elm327Session(
    private val link: ObdLink,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
) {

    sealed interface InitResult {
        data class Ready(val adapterVersion: String, val protocol: String) : InitResult
        data class Failed(val kind: ObdErrorKind) : InitResult
    }

    sealed interface PidResult {
        data class Data(val bytes: List<Int>) : PidResult
        data object NoData : PidResult
        data object Failure : PidResult
    }

    /**
     * ATZ (or ATI when the reset is silent), echo/linefeeds/spaces/headers off,
     * auto protocol, then the 0100 probe with a deadline extended on
     * SEARCHING/BUS INIT. Then ATDPN for the state label.
     */
    suspend fun initialize(): InitResult {
        var version = query("ATZ", Elm327Timings.RESET_TIMEOUT_MS)
            ?.let { Elm327Parser.parse(it, "ATZ").text }
            ?.lineSequence()
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it != "?" }

        if (version == null) {
            version = query("ATI", Elm327Timings.RESET_TIMEOUT_MS)
                ?.let { Elm327Parser.parse(it, "ATI").text }
                ?.lineSequence()
                ?.firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it != "?" }
        }
        if (version == null) return InitResult.Failed(ObdErrorKind.ADAPTER_SILENT)

        for (command in INIT_COMMANDS) {
            val reply = query(command, Elm327Timings.INIT_TIMEOUT_MS)
                ?: return InitResult.Failed(ObdErrorKind.ADAPTER_SILENT)
            if (Elm327Parser.parse(reply, command).failure) {
                return InitResult.Failed(ObdErrorKind.ADAPTER_SILENT)
            }
        }

        val probe = query(
            command = "0100",
            timeoutMs = Elm327Timings.PROBE_TIMEOUT_MS,
            extendWhileSearching = true,
        ) ?: return InitResult.Failed(ObdErrorKind.ADAPTER_SILENT)
        val parsed = Elm327Parser.parse(probe, "0100")
        if (parsed.failure) return InitResult.Failed(ObdErrorKind.ADAPTER_SILENT)
        if (parsed.noData || Elm327Parser.dataAfterHeader(parsed.bytes, 0x00) == null) {
            return InitResult.Failed(ObdErrorKind.CAR_SILENT)
        }

        return InitResult.Ready(
            adapterVersion = version,
            protocol = protocol().orEmpty(),
        )
    }

    /**
     * Walks 0100, 0120, 0140… while the next-page bit (the last bit of the
     * previous page) is set. A NO DATA/failure page ends the walk.
     */
    suspend fun supportedPids(): Set<Int> {
        val result = mutableSetOf<Int>()
        var base = 0x00
        repeat(8) {
            val command = ObdPids.command(base)
            val reply = query(command, Elm327Timings.PID_TIMEOUT_MS) ?: return result
            val parsed = Elm327Parser.parse(reply, command)
            if (parsed.failure || parsed.noData) return result
            val data = Elm327Parser.dataAfterHeader(parsed.bytes, base) ?: return result
            if (data.size < 4) return result

            for (index in 0 until 32) {
                val mask = 1 shl (7 - (index % 8))
                if ((data[index / 8] and mask) != 0) {
                    result += base + index + 1
                }
            }
            val hasNextPage = (data[3] and 0x01) != 0
            if (!hasNextPage) return result
            base += 0x20
        }
        return result
    }

    suspend fun readPid(pid: Int): PidResult {
        val command = ObdPids.command(pid)
        val reply = query(command, Elm327Timings.PID_TIMEOUT_MS) ?: return PidResult.Failure
        val parsed = Elm327Parser.parse(reply, command)
        if (parsed.failure) return PidResult.Failure
        if (parsed.noData) return PidResult.NoData
        val data = Elm327Parser.dataAfterHeader(parsed.bytes, pid) ?: return PidResult.Failure
        return PidResult.Data(data)
    }

    /** ATDPN, e.g. "A6". */
    suspend fun protocol(): String? {
        val reply = query("ATDPN", Elm327Timings.INIT_TIMEOUT_MS) ?: return null
        return Elm327Parser.parse(reply, "ATDPN")
            .text
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    /** ATRV, e.g. "12.6V" → 12.6. */
    suspend fun batteryVolts(): Float? {
        val reply = query("ATRV", Elm327Timings.INIT_TIMEOUT_MS) ?: return null
        val text = Elm327Parser.parse(reply, "ATRV").text
        return Regex("(\\d+(?:[.,]\\d+)?)").find(text)
            ?.groupValues
            ?.getOrNull(1)
            ?.replace(',', '.')
            ?.toFloatOrNull()
    }

    /**
     * Waits for 150 ms of silence (max 1.5 s), then sends ATI. Used after a
     * malformed reply before declaring the adapter lost.
     */
    suspend fun resync(): Boolean {
        val started = nowMillis()
        while (nowMillis() - started < Elm327Timings.RESYNC_MAX_WAIT_MS) {
            val stale = link.readUntilPrompt(Elm327Timings.RESYNC_SILENCE_MS)
            if (stale.isNullOrBlank()) break
            sleep(20L)
        }
        link.write("ATI")
        val reply = link.readUntilPrompt(Elm327Timings.INIT_TIMEOUT_MS) ?: return false
        val parsed = Elm327Parser.parse(reply, "ATI")
        return !parsed.failure && parsed.text.isNotBlank()
    }

    private fun query(
        command: String,
        timeoutMs: Long,
        extendWhileSearching: Boolean = false,
    ): String? {
        drain()
        link.write(command)
        var text = link.readUntilPrompt(timeoutMs) ?: return null
        if (extendWhileSearching) {
            var extensions = 0
            while (extensions < Elm327Timings.MAX_PROBE_EXTENSIONS &&
                !text.contains('>') &&
                (text.contains("SEARCHING", ignoreCase = true) ||
                    text.contains("BUS INIT", ignoreCase = true))
            ) {
                val more = link.readUntilPrompt(timeoutMs) ?: break
                text += more
                extensions++
            }
        }
        return text
    }

    private fun drain() {
        repeat(4) {
            val stale = link.readUntilPrompt(Elm327Timings.DRAIN_TIMEOUT_MS) ?: return
            if (stale.isBlank()) return
        }
    }

    private companion object {
        val INIT_COMMANDS = listOf("ATE0", "ATL0", "ATS0", "ATH0", "ATAT1", "ATSP0")
    }
}
