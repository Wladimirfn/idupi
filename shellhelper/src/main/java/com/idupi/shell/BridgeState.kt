package com.idupi.shell

import android.app.UiAutomation
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log

/** Output of a shell command executed through [UiAutomation] as uid 2000. */
data class UiShellResult(
    val ok: Boolean,
    val output: String,
)

/**
 * Process-wide bridge state (phone-shell T4).
 *
 * The instrumentation is the only writer: it marks the bridge active after it
 * holds the shell permission identity, and inactive when that identity is lost.
 * A helper process started by a provider call without instrumentation has no
 * instrumentation here, so `status` reports inactive and the executor runs
 * nothing.
 */
object BridgeState {

    private const val TAG = "IdupiShellBridge"

    @Volatile
    private var instrumentation: ShellBridgeInstrumentation? = null

    @Volatile
    private var automation: UiAutomation? = null

    @Volatile
    private var active = false

    @Synchronized
    fun attach(instrumentation: ShellBridgeInstrumentation, automation: UiAutomation) {
        this.instrumentation = instrumentation
        this.automation = automation
        this.active = true
    }

    @Synchronized
    fun markInactive() {
        active = false
    }

    fun isActive(): Boolean = active && automation != null

    /** Kicks accessibility only while the bridge holds the identity. */
    fun kickAccessibility(): Boolean {
        if (!isActive()) return false
        val current = instrumentation ?: return false
        return runCatching { current.kickAccessibility() }
            .onFailure { Log.w(TAG, "accessibility kick failed: ${it.javaClass.simpleName}") }
            .getOrDefault(false)
    }

    /**
     * Executes a closed, pre-validated system shell command through
     * [UiAutomation] so it actually runs under uid 2000 (shell) rather than
     * the helper's app UID. Never pass untrusted user input here.
     */
    fun runShellCommand(command: String): UiShellResult? {
        if (!isActive()) return null
        val ui = automation ?: return null
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val fds = ui.executeShellCommandRwe(command)
                val stdoutFd = fds[0]
                val stdinFd = fds[1]
                val stderrFd = fds[2]
                runCatching { stdinFd.close() }
                var stderrText = ""
                val stderrReader = Thread {
                    stderrText = runCatching {
                        ParcelFileDescriptor.AutoCloseInputStream(stderrFd)
                            .bufferedReader()
                            .use { it.readText().trim() }
                    }.getOrDefault("")
                }.apply {
                    isDaemon = true
                    start()
                }
                val stdoutText = ParcelFileDescriptor.AutoCloseInputStream(stdoutFd)
                    .bufferedReader()
                    .use { it.readText().trim() }
                runCatching { stderrReader.join(3_000) }
                val failed = stderrText.isNotEmpty() || looksLikeError(stdoutText)
                UiShellResult(
                    ok = !failed,
                    output = if (failed) stderrText.ifBlank { stdoutText } else stdoutText,
                )
            } else {
                val stdoutText = ui.executeShellCommand(command).use { pfd ->
                    ParcelFileDescriptor.AutoCloseInputStream(pfd)
                        .bufferedReader()
                        .use { it.readText().trim() }
                }
                UiShellResult(ok = !looksLikeError(stdoutText), output = stdoutText)
            }
        }.onFailure {
            Log.w(TAG, "ui shell command failed: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    private fun looksLikeError(text: String): Boolean {
        if (text.isBlank()) return false
        return text.contains("Exception", ignoreCase = true) ||
            text.contains("Permission denied", ignoreCase = true) ||
            text.contains("Unknown command", ignoreCase = true) ||
            text.startsWith("Error", ignoreCase = true) ||
            text.startsWith("Failed", ignoreCase = true) ||
            text.startsWith("Bad ", ignoreCase = true)
    }
}
