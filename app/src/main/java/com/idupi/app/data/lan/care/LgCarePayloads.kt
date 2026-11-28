package com.idupi.app.data.lan.care

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** LG's software information read from update/system endpoints. */
data class LgUpdateInfo(
    val model: String? = null,
    val version: String? = null,
    val firmware: String? = null,
    val securityPatch: String? = null,
)

/** Result of one LG settings read/write/readback. */
data class LgCareWrite(
    val originals: Map<String, String?>,
    val after: Map<String, String?>,
    val verified: Boolean,
)

/**
 * Exact LG webOS payload builders (home-control T7). The Luna route is locked
 * to `luna://com.webos.settingsservice/setSystemSettings` and to the catalog's
 * fixed category/settings; nothing here accepts an arbitrary URI.
 */
object LgCarePayloads {

    const val SETTINGS_LUNA_URI = "luna://com.webos.settingsservice/setSystemSettings"

    fun readPayload(category: String, keys: List<String>): JsonObject = buildJsonObject {
        put("category", category)
        put("keys", buildJsonArray { keys.forEach { add(JsonPrimitive(it)) } })
    }

    fun writePayload(category: String, settings: Map<String, String>): JsonObject =
        buildJsonObject {
            put("category", category)
            putJsonObject("settings") {
                settings.forEach { (key, value) -> put(key, value) }
            }
        }

    /**
     * The notification -> Luna alert exactly as the research documents it:
     * message " ", an empty-label button and an onclose both pointing at the
     * restricted settingsservice URI with the same params.
     */
    fun alertPayload(category: String, settings: Map<String, String>): JsonObject {
        val params = writePayload(category, settings)
        return buildJsonObject {
            put("message", " ")
            put("buttons", buildJsonArray {
                add(buildJsonObject {
                    put("label", "")
                    put("onClick", SETTINGS_LUNA_URI)
                    put("params", params)
                })
            })
            putJsonObject("onclose") {
                put("uri", SETTINGS_LUNA_URI)
                put("params", params)
            }
        }
    }

    fun closeAlertPayload(alertId: String): JsonObject = buildJsonObject {
        put("alertId", alertId)
    }

    /** Flattens `payload.settings` (or the payload itself) to string values. */
    fun parseSettings(payload: JsonObject?): Map<String, String?> {
        if (payload == null) return emptyMap()
        val source = (payload["settings"] as? JsonObject) ?: payload
        return source.mapValues { (_, value) ->
            (value as? JsonPrimitive)?.contentOrNull
        }
    }

    fun parseAlertId(payload: JsonObject?): String? =
        (payload?.get("alertId") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    fun parseUpdateInfo(payload: JsonObject?): LgUpdateInfo {
        if (payload == null) return LgUpdateInfo()
        fun text(key: String): String? =
            (payload[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val model = text("product_name") ?: text("modelName") ?: text("model")
        val version = text("major_ver")?.let { major ->
            val minor = text("minor_ver")
            if (minor != null) "$major.$minor" else major
        } ?: text("version")
        val firmware = text("firmwareVersion") ?: text("sdkVersion")
        return LgUpdateInfo(model = model, version = version, firmware = firmware)
    }

    fun parseSystemInfo(payload: JsonObject?): LgUpdateInfo {
        if (payload == null) return LgUpdateInfo()
        fun text(key: String): String? =
            (payload[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return LgUpdateInfo(
            model = text("modelName") ?: text("model"),
            firmware = text("firmwareVersion"),
            version = text("sdkVersion"),
        )
    }

    fun returnValue(payload: JsonObject?): Boolean? =
        (payload?.get("returnValue") as? JsonPrimitive)?.booleanOrNull

    /** `payload` when `returnValue` is not false; null otherwise. */
    fun accepted(payload: JsonObject?): JsonObject? {
        val objectPayload = payload ?: return null
        return if (returnValue(objectPayload) == false) null else objectPayload
    }

    fun errorText(payload: JsonObject?): String? =
        (payload?.get("errorText") as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Exposed for the alert test: the exact nested params object. */
    fun alertButtonParams(alert: JsonObject): JsonObject? =
        ((alert["buttons"] as? JsonArray)?.firstOrNull() as? JsonObject)
            ?.get("params")
            ?.jsonObject
}
