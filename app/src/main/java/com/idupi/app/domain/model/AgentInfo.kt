package com.idupi.app.domain.model

import kotlinx.serialization.Serializable

/**
 * One CLI agent the PC detected on its PATH (G1).
 *
 * [id] is the stable key the app sends back when it opens a terminal
 * (`claude`, `opencode`, ...); [label] is the ready-to-show name; [command] is
 * the executable the server probed; [available] says whether it was found.
 *
 * Defaults on every field so a wire-shape change on the server can never break
 * deserialisation (the client Json ignores unknown keys).
 */
@Serializable
data class AgentInfo(
    val id: String = "",
    val label: String = "",
    val command: String = "",
    val available: Boolean = false
)
