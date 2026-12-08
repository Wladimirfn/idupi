package com.idupi.app.ui.iducar.model

/** Screen-space point for a 2D marker over the 3D model, in pixels. */
data class IduCarScreenPoint(val x: Float, val y: Float)

/**
 * Pure world→screen projection for the A5 alert markers. The render thread
 * publishes the camera's view-projection matrix; this code only does the math,
 * so it is testable on the JVM.
 */
object IduCarModelProjection {

    /** Column-major 4x4 multiplication (same layout as Filament). */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        require(a.size >= 16 && b.size >= 16)
        val out = FloatArray(16)
        for (column in 0 until 4) {
            for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) {
                    sum += a[k * 4 + row] * b[column * 4 + k]
                }
                out[column * 4 + row] = sum
            }
        }
        return out
    }

    /** Projects a world point; null when behind the camera or outside depth. */
    fun project(
        viewProjection: FloatArray,
        x: Float,
        y: Float,
        z: Float,
        width: Int,
        height: Int,
    ): IduCarScreenPoint? {
        if (viewProjection.size < 16 || width <= 0 || height <= 0) return null
        val clipX = viewProjection[0] * x + viewProjection[4] * y + viewProjection[8] * z +
            viewProjection[12]
        val clipY = viewProjection[1] * x + viewProjection[5] * y + viewProjection[9] * z +
            viewProjection[13]
        val clipZ = viewProjection[2] * x + viewProjection[6] * y + viewProjection[10] * z +
            viewProjection[14]
        val clipW = viewProjection[3] * x + viewProjection[7] * y + viewProjection[11] * z +
            viewProjection[15]
        if (clipW <= 0f) return null
        val ndcX = clipX / clipW
        val ndcY = clipY / clipW
        val ndcZ = clipZ / clipW
        if (ndcZ < -1f || ndcZ > 1f) return null
        return IduCarScreenPoint(
            x = (ndcX * 0.5f + 0.5f) * width,
            y = (1f - (ndcY * 0.5f + 0.5f)) * height,
        )
    }
}
