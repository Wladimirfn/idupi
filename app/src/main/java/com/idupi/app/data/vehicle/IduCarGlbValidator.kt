package com.idupi.app.data.vehicle

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Reasons the phone refuses an imported car model. */
enum class IduCarGlbProblem {
    NOT_GLB,
    UNSUPPORTED_VERSION,
    TRUNCATED,
    MALFORMED_JSON,
    TOO_LARGE,
    TOO_MANY_TRIANGLES,
}

sealed interface IduCarGlbValidation {
    data class Valid(val triangles: Int, val bytes: Int) : IduCarGlbValidation
    data class Invalid(
        val problem: IduCarGlbProblem,
        val bytes: Int,
        val triangles: Int? = null,
    ) : IduCarGlbValidation
}

/**
 * Pure GLB gate for the owner's imported model (A5). It reads only the JSON
 * chunk from the file bytes: magic/version/length, then the mesh primitives to
 * count triangles. No renderer or Android API involved.
 */
object IduCarGlbValidator {

    const val MAX_BYTES = 15 * 1024 * 1024
    const val MAX_TRIANGLES = 150_000

    private const val MAGIC = 0x46546C67
    private const val CHUNK_JSON = 0x4E4F534A

    fun inspect(
        bytes: ByteArray,
        maxBytes: Int = MAX_BYTES,
        maxTriangles: Int = MAX_TRIANGLES,
    ): IduCarGlbValidation {
        if (bytes.size > maxBytes) {
            return IduCarGlbValidation.Invalid(IduCarGlbProblem.TOO_LARGE, bytes.size)
        }
        if (bytes.size < 20) {
            return IduCarGlbValidation.Invalid(
                if (bytes.size >= 4 && readInt(bytes, 0) != MAGIC) {
                    IduCarGlbProblem.NOT_GLB
                } else {
                    IduCarGlbProblem.TRUNCATED
                },
                bytes.size,
            )
        }
        if (readInt(bytes, 0) != MAGIC) {
            return IduCarGlbValidation.Invalid(IduCarGlbProblem.NOT_GLB, bytes.size)
        }
        if (readInt(bytes, 4) != 2) {
            return IduCarGlbValidation.Invalid(IduCarGlbProblem.UNSUPPORTED_VERSION, bytes.size)
        }
        val declaredLength = readInt(bytes, 8)
        if (declaredLength < 20 || declaredLength > bytes.size) {
            return IduCarGlbValidation.Invalid(IduCarGlbProblem.TRUNCATED, bytes.size)
        }

        var offset = 12
        var json: String? = null
        while (offset + 8 <= declaredLength) {
            val chunkLength = readInt(bytes, offset)
            val chunkType = readInt(bytes, offset + 4)
            val dataStart = offset + 8
            if (chunkLength < 0 || dataStart + chunkLength > declaredLength) {
                return IduCarGlbValidation.Invalid(IduCarGlbProblem.TRUNCATED, bytes.size)
            }
            if (chunkType == CHUNK_JSON && json == null) {
                json = runCatching {
                    String(bytes, dataStart, chunkLength, Charsets.UTF_8).trimEnd('\u0000', ' ')
                }.getOrNull()
            }
            offset = dataStart + chunkLength
            if (offset % 4 != 0) offset += 4 - (offset % 4)
        }
        if (json.isNullOrBlank()) {
            return IduCarGlbValidation.Invalid(IduCarGlbProblem.TRUNCATED, bytes.size)
        }
        val root = runCatching { Json.parseToJsonElement(json).jsonObject }.getOrNull()
            ?: return IduCarGlbValidation.Invalid(IduCarGlbProblem.MALFORMED_JSON, bytes.size)

        val accessors = root["accessors"]?.jsonArray
        val meshes = root["meshes"]?.jsonArray ?: return IduCarGlbValidation.Valid(0, bytes.size)
        var triangles = 0L
        for (mesh in meshes) {
            val primitives = mesh.jsonObject["primitives"]?.jsonArray ?: continue
            for (primitive in primitives) {
                val obj = primitive.jsonObject
                val mode = obj["mode"]?.jsonPrimitive?.intOrNull ?: 4
                if (mode != 4) continue
                val indexRef = obj["indices"]?.jsonPrimitive?.intOrNull
                val positionRef = obj["attributes"]
                    ?.jsonObject
                    ?.get("POSITION")
                    ?.jsonPrimitive
                    ?.intOrNull
                val accessorRef = indexRef ?: positionRef ?: continue
                val count = accessors
                    ?.getOrNull(accessorRef)
                    ?.jsonObject
                    ?.get("count")
                    ?.jsonPrimitive
                    ?.intOrNull
                    ?: continue
                triangles += count / 3
            }
        }
        val triangleCount = triangles.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (triangleCount > maxTriangles) {
            return IduCarGlbValidation.Invalid(
                IduCarGlbProblem.TOO_MANY_TRIANGLES,
                bytes.size,
                triangleCount,
            )
        }
        return IduCarGlbValidation.Valid(triangleCount, bytes.size)
    }

    private fun readInt(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)
}
