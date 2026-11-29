package com.idupi.app.data.xiaomi.miio

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * MiOT spec documents (research §3): `instances?status=released` maps a model
 * to its latest URN, and `/instance?type=<urn>` describes services, properties
 * and actions. Only the fields the controls use are declared; the JSON is kept
 * permissive so a new spec release cannot break the parser.
 */
@Serializable
data class MiotInstanceRef(
    val model: String = "",
    val version: Int = 0,
    val type: String = "",
    val ts: Long = 0,
)

@Serializable
data class MiotInstanceList(
    val instances: List<MiotInstanceRef> = emptyList(),
)

@Serializable
data class MiotInstanceDoc(
    val type: String = "",
    val description: String = "",
    val services: List<MiotServiceDoc> = emptyList(),
)

@Serializable
data class MiotServiceDoc(
    val iid: Int = 0,
    val type: String = "",
    val description: String = "",
    val properties: List<MiotPropertyDoc> = emptyList(),
    val actions: List<MiotActionDoc> = emptyList(),
)

@Serializable
data class MiotPropertyDoc(
    val iid: Int = 0,
    val type: String = "",
    val description: String = "",
    val format: String = "",
    val access: List<String> = emptyList(),
    val unit: String? = null,
    @SerialName("value-list")
    val valueList: List<MiotValueDoc> = emptyList(),
    @SerialName("value-range")
    val valueRange: List<Double> = emptyList(),
)

@Serializable
data class MiotValueDoc(
    val value: Long = 0,
    val description: String = "",
)

@Serializable
data class MiotActionDoc(
    val iid: Int = 0,
    val type: String = "",
    val description: String = "",
    /** Property iids this action reads, as the spec lists them (`"in":[3]`). */
    @SerialName("in")
    val input: List<Int> = emptyList(),
    /** Property iids this action writes. */
    @SerialName("out")
    val output: List<Int> = emptyList(),
)

internal object MiotSpecJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun decode(text: String): MiotInstanceDoc = json.decodeFromString(text)

    fun decodeList(text: String): MiotInstanceList = json.decodeFromString(text)
}
