package com.idupi.app.data.inbox.ai

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Close gate for one LiteRT-LM `Conversation`/`Session` native handle.
 *
 * The native callback thread and the Kotlin caller that closes the handle are
 * not synchronized by the library: closing while a callback is still in
 * flight crashed inside `liblitertlm_jni.so` (`callback_thread`, 2026-12-04).
 * This gate coordinates them:
 *
 * - [callbacksAllowed] turns false at [markClosed], so late callbacks no-op
 *   instead of touching client state.
 * - after [requestCancel] the closer waits for a terminal callback
 *   (`onDone`/`onError`) through [awaitTerminal] with a bounded grace before
 *   letting the caller close the handle.
 *
 * Pure JVM state so it is unit tested without LiteRT or Android.
 */
internal class LiteRtCloseGate {

    private val terminal = CountDownLatch(1)

    @Volatile
    private var closed = false

    @Volatile
    private var cancelRequested = false

    /** True while a native callback may still mutate client state. */
    fun callbacksAllowed(): Boolean = !closed

    /** Marks that `cancelProcess()` was requested for this handle. */
    fun requestCancel() {
        cancelRequested = true
    }

    fun isCancelRequested(): Boolean = cancelRequested

    /** `onDone`/`onError` reached: the native call is over. */
    fun onTerminalCallback() {
        terminal.countDown()
    }

    /** Stops callbacks from touching client state just before `close()`. */
    fun markClosed() {
        closed = true
    }

    /**
     * Waits up to [timeoutMs] for a terminal callback.
     * Returns true when it arrived in time.
     */
    fun awaitTerminal(timeoutMs: Long): Boolean =
        if (timeoutMs <= 0L) {
            terminal.count == 0L
        } else {
            terminal.await(timeoutMs, TimeUnit.MILLISECONDS)
        }

    companion object {
        /** Bounded grace the closer gives the native callback after a cancel. */
        const val DEFAULT_TIMEOUT_MS = 3_000L
    }
}
