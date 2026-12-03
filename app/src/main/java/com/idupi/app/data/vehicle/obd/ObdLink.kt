package com.idupi.app.data.vehicle.obd

/**
 * Raw transport to an ELM327 adapter.
 *
 * The session owns the protocol; implementations only move bytes. [open] is
 * suspend so the Bluetooth link can enforce its reopen gap, [close] is safe to
 * call from another thread and must cancel a blocking [readUntilPrompt].
 */
interface ObdLink {
    suspend fun open()

    /** Sends one command; the implementation appends the `\r` terminator. */
    fun write(command: String)

    /**
     * Reads until the ELM `>` prompt or [deadlineMs] elapses, returning what was
     * received (possibly partial). Returns null when nothing arrived or the link
     * was closed. Never blocks past the deadline, except for the tiny poll slice.
     */
    fun readUntilPrompt(deadlineMs: Long): String?

    fun close()
}
