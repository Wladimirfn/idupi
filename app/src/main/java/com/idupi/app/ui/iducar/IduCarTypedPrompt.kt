package com.idupi.app.ui.iducar

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow

/**
 * R9c: the decision half of the phone-side typed prompt.
 *
 * The car display has no practical keyboard, so the input happens on the
 * phone. This object is pure (no Android imports) so the blank rule and the
 * log contract are unit tested without an Activity.
 */
internal object IduCarTypedPromptPolicy {

    const val PLACEHOLDER = "Escribe al asistente"
    const val SEND_LABEL = "Enviar"
    const val CANCEL_LABEL = "Cancelar"
    const val TITLE = "Escribir al asistente"

    /** The only two log lines the feature writes; the text never appears. */
    const val OPENED_LOG = "typed prompt: phone input opened"

    /** Trims the input; null means "ignore": a blank prompt never dispatches. */
    fun normalize(raw: String?): String? = raw?.trim()?.takeIf { it.isNotEmpty() }

    /** Length only: the prompt text must never reach a log line. */
    fun submittedLogLine(prompt: String): String = "typed prompt: submitted len=${prompt.length}"
}

/**
 * Process-wide handoff from [IduCarTypePromptActivity] back to the cockpit
 * host. `replay = 0` means a prompt typed before a host is collecting is never
 * replayed later; `extraBufferCapacity = 1` covers the submit/finish race.
 * The host then runs the same path as a recognized spoken prompt.
 */
internal object IduCarTypedPromptBus {

    private val _prompts = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    val prompts: SharedFlow<String> = _prompts.asSharedFlow()

    /** Returns false for blank input; the caller closes only on true. */
    fun submit(raw: String): Boolean {
        val prompt = IduCarTypedPromptPolicy.normalize(raw) ?: return false
        return _prompts.tryEmit(prompt)
    }
}
