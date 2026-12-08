package com.idupi.app.ui.iducar

/**
 * Protects the cockpit top bar from the tap that left immersive web mode.
 *
 * On the DHU the same pointer-up that pressed "Salir" was delivered again over
 * the freshly composed top bar and started steering-key learning. Top-bar
 * actions consult [isBlocked] and ignore input inside the window (T4i).
 */
internal object IduCarTapThroughGuard {

    const val WINDOW_MS = 400L

    fun isBlocked(lastExitAtMillis: Long, nowMillis: Long): Boolean =
        lastExitAtMillis > 0L && nowMillis - lastExitAtMillis <= WINDOW_MS
}
