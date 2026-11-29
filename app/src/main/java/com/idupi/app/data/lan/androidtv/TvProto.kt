package com.idupi.app.data.lan.androidtv

import java.io.ByteArrayOutputStream

/**
 * The hand-written protobuf subset the Android TV Remote v2 protocol needs
 * (lan-devices T2). No protobuf dependency: a tiny writer/reader with varints
 * and length-delimited fields covers both the proto2 pairing messages and the
 * proto3 remote messages in the research notes.
 */
internal class ProtoWriter {

    private val out = ByteArrayOutputStream()

    fun varint(field: Int, value: Long): ProtoWriter {
        tag(field, WIRE_VARINT)
        writeVarint(value)
        return this
    }

    fun int32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong())

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1L else 0L)

    fun string(field: Int, value: String): ProtoWriter =
        bytes(field, value.toByteArray(Charsets.UTF_8))

    fun enum(field: Int, code: Int): ProtoWriter = varint(field, code.toLong())

    fun bytes(field: Int, value: ByteArray): ProtoWriter {
        tag(field, WIRE_LENGTH_DELIMITED)
        writeVarint(value.size.toLong())
        out.write(value)
        return this
    }

    fun message(field: Int, block: ProtoWriter.() -> Unit): ProtoWriter {
        val nested = ProtoWriter().apply(block)
        return bytes(field, nested.toByteArray())
    }

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, wireType: Int) {
        writeVarint(((field shl 3) or wireType).toLong())
    }

    private fun writeVarint(value: Long) {
        var current = value
        while (true) {
            if ((current and 0x7FL.inv()) == 0L) {
                out.write(current.toInt())
                return
            }
            out.write(((current and 0x7F) or 0x80).toInt())
            current = current ushr 7
        }
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LENGTH_DELIMITED = 2
        const val WIRE_FIXED32 = 5
    }
}

internal class ProtoReader(private val data: ByteArray) {

    private var index = 0

    fun hasMore(): Boolean = index < data.size

    /** Next tag; the caller branches on `tag ushr 3` and `tag and 7`. */
    fun nextTag(): Int {
        val value = readVarint()
        if (value < 0 || value > Int.MAX_VALUE) throw IllegalArgumentException("tag inválido")
        return value.toInt()
    }

    fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            if (index >= data.size) throw IllegalArgumentException("varint truncado")
            val byte = data[index].toInt() and 0xFF
            index++
            result = result or ((byte and 0x7F).toLong() shl shift)
            if ((byte and 0x80) == 0) return result
            shift += 7
            if (shift > 63) throw IllegalArgumentException("varint demasiado largo")
        }
    }

    fun readBytes(): ByteArray {
        val length = readVarint()
        if (length < 0 || length > Int.MAX_VALUE) throw IllegalArgumentException("bytes inválidos")
        val size = length.toInt()
        if (size > data.size - index) throw IllegalArgumentException("mensaje truncado")
        return data.copyOfRange(index, index + size).also { index += size }
    }

    fun readString(): String = String(readBytes(), Charsets.UTF_8)

    fun skip(wireType: Int) {
        when (wireType) {
            ProtoWriter.WIRE_VARINT -> readVarint()
            ProtoWriter.WIRE_FIXED64 -> advance(8)
            ProtoWriter.WIRE_LENGTH_DELIMITED -> {
                val length = readVarint()
                if (length < 0 || length > Int.MAX_VALUE) {
                    throw IllegalArgumentException("longitud inválida")
                }
                advance(length.toInt())
            }
            ProtoWriter.WIRE_FIXED32 -> advance(4)
            else -> throw IllegalArgumentException("wire type desconocido: $wireType")
        }
    }

    private fun advance(count: Int) {
        if (count < 0 || count > data.size - index) throw IllegalArgumentException("mensaje truncado")
        index += count
    }
}

/**
 * Buffer for the stream framing: unsigned varint byte length, then the message.
 * Reads may split a frame anywhere, and several frames may arrive at once, so
 * [feed] returns every complete frame and keeps the remainder.
 */
class TvFrameDecoder(private val maxFrameBytes: Int = DEFAULT_MAX_FRAME) {

    private var pending = ByteArray(0)

    fun feed(data: ByteArray, offset: Int = 0, length: Int = data.size): List<ByteArray> {
        if (length <= 0) return emptyList()
        val combined = ByteArray(pending.size + length)
        pending.copyInto(combined)
        data.copyInto(combined, pending.size, offset, offset + length)

        var position = 0
        val frames = mutableListOf<ByteArray>()
        while (true) {
            val header = readVarint(combined, position) ?: break
            val size = header.first
            if (size < 0 || size > maxFrameBytes) {
                throw IllegalArgumentException("frame demasiado grande")
            }
            val start = position + header.second
            if (combined.size - start < size) break
            frames += combined.copyOfRange(start, start + size.toInt())
            position = start + size.toInt()
        }
        pending = combined.copyOfRange(position, combined.size)
        return frames
    }

    private fun readVarint(data: ByteArray, start: Int): Pair<Long, Int>? {
        var result = 0L
        var shift = 0
        var index = start
        while (index < data.size) {
            val byte = data[index].toInt() and 0xFF
            result = result or ((byte and 0x7F).toLong() shl shift)
            index++
            if ((byte and 0x80) == 0) return result to (index - start)
            shift += 7
            if (shift > 63) throw IllegalArgumentException("varint demasiado largo")
        }
        return null
    }

    private companion object {
        const val DEFAULT_MAX_FRAME = 1 shl 20
    }
}
