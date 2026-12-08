package com.idupi.app.data.vehicle.obd

/** Scripted ELM327 transport for JVM tests; no Android APIs. */
class FakeObdLink(
    var echo: Boolean = false,
    var silent: Boolean = false,
) : ObdLink {

    private val replies = mutableMapOf<String, ArrayDeque<String>>()

    val commands = mutableListOf<String>()
    val readTimeouts = mutableListOf<Long>()

    var opened = false
    var closed = false

    fun reply(command: String, vararg chunks: String) {
        replies[command] = ArrayDeque(chunks.toList())
    }

    fun replyAll(
        command: String,
        count: Int,
        vararg chunks: String,
    ) {
        replies[command] = ArrayDeque(List(count) { chunks.toList() }.flatten())
    }

    override suspend fun open() {
        opened = true
    }

    override fun write(command: String) {
        commands += command
    }

    override fun readUntilPrompt(deadlineMs: Long): String? {
        readTimeouts += deadlineMs
        if (silent) return null
        val command = commands.lastOrNull() ?: return null
        val queue = replies[command] ?: return null
        val chunk = queue.removeFirstOrNull() ?: return null
        return if (echo) "$command\r$chunk" else chunk
    }

    override fun close() {
        closed = true
    }
}
