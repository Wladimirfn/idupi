package com.idupi.app.data.vehicle

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IduCarGlbValidatorTest {

    private fun writeInt(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
        out[offset + 2] = ((value shr 16) and 0xFF).toByte()
        out[offset + 3] = ((value shr 24) and 0xFF).toByte()
    }

    private fun glb(
        json: String,
        version: Int = 2,
        magic: Int = 0x46546C67,
        declaredLength: Int? = null,
    ): ByteArray {
        val jsonBytes = json.toByteArray()
        val padded = (jsonBytes.size + 3) / 4 * 4
        val total = 12 + 8 + padded
        val out = ByteArray(total)
        writeInt(out, 0, magic)
        writeInt(out, 4, version)
        writeInt(out, 8, declaredLength ?: total)
        writeInt(out, 12, padded)
        writeInt(out, 16, 0x4E4F534A)
        jsonBytes.copyInto(out, 20)
        for (i in 20 + jsonBytes.size until 20 + padded) out[i] = ' '.code.toByte()
        return out
    }

    private fun modelJson(indicesCount: Int, mode: Int = 4): String = """
        {
          "asset": {"version": "2.0"},
          "meshes": [{"primitives": [{"attributes": {"POSITION": 0}, "indices": 1, "mode": $mode}]}],
          "accessors": [{"count": $indicesCount, "type": "VEC3"}, {"count": $indicesCount, "type": "SCALAR"}]
        }
    """.trimIndent()

    @Test
    fun `a small GLB passes and counts triangles`() {
        val result = IduCarGlbValidator.inspect(glb(modelJson(30)))
        assertTrue(result is IduCarGlbValidation.Valid)
        assertEquals(10, (result as IduCarGlbValidation.Valid).triangles)
    }

    @Test
    fun `the triangle limit rejects a dense model`() {
        val result = IduCarGlbValidator.inspect(glb(modelJson(450_003)))
        assertTrue(result is IduCarGlbValidation.Invalid)
        assertEquals(
            IduCarGlbProblem.TOO_MANY_TRIANGLES,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }

    @Test
    fun `non triangle primitives are not counted`() {
        val result = IduCarGlbValidator.inspect(glb(modelJson(300, mode = 0)))
        assertEquals(0, (result as IduCarGlbValidation.Valid).triangles)
    }

    @Test
    fun `bad magic is rejected`() {
        val result = IduCarGlbValidator.inspect(glb(modelJson(30), magic = 0x12345678))
        assertEquals(
            IduCarGlbProblem.NOT_GLB,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }

    @Test
    fun `GLB version one is rejected`() {
        val result = IduCarGlbValidator.inspect(glb(modelJson(30), version = 1))
        assertEquals(
            IduCarGlbProblem.UNSUPPORTED_VERSION,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }

    @Test
    fun `a declared length beyond the bytes is truncated`() {
        val bytes = glb(modelJson(30), declaredLength = 10_000)
        val result = IduCarGlbValidator.inspect(bytes)
        assertEquals(
            IduCarGlbProblem.TRUNCATED,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }

    @Test
    fun `malformed JSON is rejected`() {
        val result = IduCarGlbValidator.inspect(glb("{not json"))
        assertEquals(
            IduCarGlbProblem.MALFORMED_JSON,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }

    @Test
    fun `the byte limit is enforced`() {
        val bytes = ByteArray(IduCarGlbValidator.MAX_BYTES + 1)
        writeInt(bytes, 0, 0x46546C67)
        writeInt(bytes, 4, 2)
        writeInt(bytes, 8, bytes.size)
        val result = IduCarGlbValidator.inspect(bytes)
        assertEquals(
            IduCarGlbProblem.TOO_LARGE,
            (result as IduCarGlbValidation.Invalid).problem,
        )
    }
}
