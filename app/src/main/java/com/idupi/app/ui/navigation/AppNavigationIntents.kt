package com.idupi.app.ui.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One-shot navigation requests that originate outside the Compose tree
 * (a notification tap delivered to MainActivity). AppNavigation observes
 * [pending], navigates, and clears it.
 */
object AppNavigationIntents {

    /** Intent extra naming the PTY a project opened from the bubble must show. */
    const val EXTRA_OPEN_PTY = "com.idupi.app.extra.OPEN_PTY"

    private val _pending = MutableStateFlow<Screen?>(null)
    val pending: StateFlow<Screen?> = _pending.asStateFlow()

    private val _pendingPtyId = MutableStateFlow<String?>(null)

    /** One-shot PTY id for [Screen.PTY_TERMINAL]; null when none was asked. */
    val pendingPtyId: StateFlow<String?> = _pendingPtyId.asStateFlow()

    @Synchronized
    fun request(screen: Screen) {
        _pending.value = screen
    }

    /** Opens the interactive terminal on the phone for [ptyId] (G2). */
    @Synchronized
    fun requestPtyTerminal(ptyId: String) {
        _pendingPtyId.value = ptyId
        _pending.value = Screen.PTY_TERMINAL
    }

    @Synchronized
    fun clear() {
        _pending.value = null
    }

    @Synchronized
    fun clearPtyId() {
        _pendingPtyId.value = null
    }
}
