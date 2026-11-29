package com.idupi.app.data.health.scale

/** One captured advertisement, already redacted for display/copy. */
data class ScaleFrameRecord(
    val productId: Int,
    val frameControl: Int,
    val counter: Int,
    val length: Int,
    val encrypted: Boolean,
    val objectId: Int?,
    val macSuffix: String?,
    val rawHex: String,
    val isS200: Boolean,
    val capturedAtMillis: Long,
    /** `FE95`, `0x181D` or `0x181B`. */
    val source: String = "FE95",
)

/**
 * In-memory capture of the last [max] MiBeacon frames (polish round T6).
 * Nothing is persisted: the owner listens, copies the diagnostics if wanted,
 * and the next scan starts clean.
 */
class ScaleFrameLog(private val max: Int = MAX_FRAMES) {

    private val frames = ArrayDeque<ScaleFrameRecord>()

    @Synchronized
    fun add(record: ScaleFrameRecord) {
        if (frames.size >= max) frames.removeFirst()
        frames.addLast(record)
    }

    @Synchronized
    fun snapshot(): List<ScaleFrameRecord> = frames.toList()

    @Synchronized
    fun clear() = frames.clear()

    @Synchronized
    fun size(): Int = frames.size

    companion object {
        const val MAX_FRAMES = 200

        /** Plain-text block for "Copiar"; the MAC is only its last two bytes. */
        fun copyText(frames: List<ScaleFrameRecord>): String = buildString {
            appendLine("# IDUPI Xiaomi scale capture (MAC redacted)")
            appendLine("# source product fc counter len encrypted object mac raw")
            frames.forEachIndexed { index, frame ->
                append(index + 1)
                append(" source=").append(frame.source)
                append(" product=0x").append("%04X".format(frame.productId))
                append(" fc=0x").append("%04X".format(frame.frameControl))
                append(" counter=").append(frame.counter)
                append(" len=").append(frame.length)
                append(" encrypted=").append(frame.encrypted)
                append(" object=").append(frame.objectId?.let { "0x%04X".format(it) } ?: "-")
                append(" mac=").append(frame.macSuffix?.let { "…:$it" } ?: "-")
                appendLine()
                append("   raw=").appendLine(frame.rawHex)
            }
        }
    }
}
