package com.idupi.app.data.remote

import com.idupi.app.domain.model.AppSettings
import com.idupi.app.domain.model.AppSettingsPartial
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * Decodes one `/api/v1/app-settings/stream` frame. The stream only publishes
 * `settings`; comments/keepalives never reach this function because
 * [SseFrameParser] drops them. Malformed payloads decode to null instead of
 * breaking the stream.
 */
internal fun parseAppSettingsFrame(json: Json, frame: SseFrame): AppSettings? {
    if (frame.event != "settings") return null
    return runCatching {
        json.decodeFromString(AppSettings.serializer(), frame.data)
    }.getOrNull()
}

/**
 * Builds the PUT body by hand instead of relying on `encodeDefaults`: a partial
 * update must never send `"theme": null` (the server rejects it), and a custom
 * colour block must always carry its four values even when one of them equals
 * the compile-time default.
 */
internal fun appSettingsPatchJson(
    partial: AppSettingsPartial,
    baseRevision: Int? = null,
): JsonObject = buildJsonObject {
    partial.theme?.let { theme ->
        putJsonObject("theme") {
            theme.mode?.let { put("mode", it) }
            theme.preset?.let { put("preset", it) }
            theme.custom?.let { custom ->
                putJsonObject("custom") {
                    put("accentArgb", custom.accentArgb)
                    put("backgroundArgb", custom.backgroundArgb)
                    put("cardArgb", custom.cardArgb)
                    put("textArgb", custom.textArgb)
                }
            }
        }
    }
    partial.agent?.let { agent ->
        putJsonObject("agent") {
            agent.agent?.let { put("agent", it) }
            agent.provider?.let { put("provider", it) }
            agent.model?.let { put("model", it) }
            agent.effort?.let { put("effort", it) }
            agent.terminalAgentId?.let { put("terminalAgentId", it) }
            agent.bindings?.let { bindings ->
                putJsonObject("bindings") {
                    bindings.forEach { (agentId, binding) ->
                        putJsonObject(agentId) {
                            binding.provider?.let { put("provider", it) }
                            binding.model?.let { put("model", it) }
                            binding.effort?.let { put("effort", it) }
                        }
                    }
                }
            }
        }
    }
    (baseRevision ?: partial.baseRevision)?.let { put("baseRevision", it) }
}
