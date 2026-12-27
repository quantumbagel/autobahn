// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wire

import java.io.ByteArrayOutputStream

/** Why bytes from the other side could not be read. Never carries the bytes themselves. */
sealed class WireError(message: String) : Exception(message) {
    /** A frame or message larger than the cap; nothing of that size was allocated. */
    class TooLarge(val size: Long, val limit: Long) : WireError("size $size exceeds the limit $limit")

    /** Structurally wrong: bad header, orphan fragment, length mismatch, truncated field, bad varint. */
    class Malformed(detail: String) : WireError(detail)

    /**
     * More of something than a cap allows (fragments held for unfinished messages, messages before authentication,
     * messages or events waiting to be handled); refused rather than kept.
     */
    class LimitExceeded(val what: String, val count: Long, val limit: Long) :
        WireError("$what: $count exceeds the limit $limit")
}

/** Protobuf wire types used by the protocol. Group types (3, 4) are refused. */
object WireType {
    const val VARINT: Int = 0
    const val FIXED64: Int = 1
    const val LENGTH_DELIMITED: Int = 2
    const val FIXED32: Int = 5
}

/**
 * A minimal protobuf writer: varints, zigzag, bool, fixed32/64, length-delimited bytes, strings and nested messages.
 * Field order is the caller's order, so encodings are deterministic and golden-testable.
 */
class ProtoWriter {
    private val out = ByteArrayOutputStream()

    fun toByteArray(): ByteArray = out.toByteArray()

    private fun tag(field: Int, type: Int) {
        require(field in 1..MAX_FIELD) { "field number out of range: $field" }
        rawVarint((field.toLong() shl 3) or type.toLong())
    }

    fun rawVarint(value: Long) {
        var v = value
        while (true) {
            if (v and 0x7FL.inv() == 0L) {
                out.write(v.toInt())
                return
            }
            out.write(((v and 0x7F) or 0x80).toInt())
            v = v ushr 7
        }
    }

    /** int32/int64/uint32/uint64/enum. A negative int32 is sign-extended to ten bytes, as protobuf requires. */
    fun varint(field: Int, value: Long): ProtoWriter = apply {
        tag(field, WireType.VARINT)
        rawVarint(value)
    }

    fun int32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong())

    fun uint32(field: Int, value: Int): ProtoWriter = varint(field, value.toLong() and 0xFFFF_FFFFL)

    fun sint32(field: Int, value: Int): ProtoWriter =
        varint(field, ((value shl 1) xor (value shr 31)).toLong() and 0xFFFF_FFFFL)

    fun bool(field: Int, value: Boolean): ProtoWriter = varint(field, if (value) 1 else 0)

    fun fixed32(field: Int, value: Int): ProtoWriter = apply {
        tag(field, WireType.FIXED32)
        for (i in 0 until 4) out.write((value ushr (8 * i)) and 0xFF)
    }

    fun fixed64(field: Int, value: Long): ProtoWriter = apply {
        tag(field, WireType.FIXED64)
        for (i in 0 until 8) out.write(((value ushr (8 * i)) and 0xFF).toInt())
    }

    fun bytes(field: Int, value: ByteArray): ProtoWriter = apply {
        tag(field, WireType.LENGTH_DELIMITED)
        rawVarint(value.size.toLong())
        out.write(value)
    }

    fun string(field: Int, value: String): ProtoWriter = bytes(field, value.toByteArray(Charsets.UTF_8))

    fun message(field: Int, build: ProtoWriter.() -> Unit): ProtoWriter =
        bytes(field, ProtoWriter().apply(build).toByteArray())

    companion object {
        const val MAX_FIELD: Int = (1 shl 29) - 1

        fun encode(build: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(build).toByteArray()
    }
}

/** One decoded field. [varint] holds varint and fixed values; [bytes] holds length-delimited content. */
class ProtoField(val number: Int, val wireType: Int, val varint: Long, val bytes: ByteArray?) {
    val asInt: Int get() = varint.toInt()
    val asBool: Boolean get() = varint != 0L
    val asSint32: Int get() = ((varint ushr 1).toInt()) xor -(varint and 1).toInt()
    val asString: String get() = String(requireBytes(), Charsets.UTF_8)

    fun requireBytes(): ByteArray =
        bytes ?: throw WireError.Malformed("field $number: expected length-delimited, got wire type $wireType")

    /** Values of a repeated scalar field, packed (one length-delimited run) or not (this single value). */
    fun packedOrSingle(): List<Long> = if (wireType == WireType.LENGTH_DELIMITED) {
        val r = ProtoReader(requireBytes())
        buildList { while (r.hasMore) add(r.readRawVarint()) }
    } else {
        listOf(varint)
    }
}

/**
 * A minimal protobuf reader over one buffer. Every length is checked against the remaining bytes before anything is
 * copied, so a hostile length cannot cause a large allocation; unknown fields are skipped.
 */
class ProtoReader(private val buf: ByteArray, private var pos: Int = 0, private val end: Int = buf.size) {
    val hasMore: Boolean get() = pos < end

    fun readRawVarint(): Long {
        var result = 0L
        var shift = 0
        while (shift < 64) {
            if (pos >= end) throw WireError.Malformed("truncated varint")
            val b = buf[pos++].toInt() and 0xFF
            result = result or ((b and 0x7F).toLong() shl shift)
            if (b and 0x80 == 0) return result
            shift += 7
        }
        throw WireError.Malformed("varint longer than ten bytes")
    }

    private fun readLittleEndian(n: Int): Long {
        if (end - pos < n) throw WireError.Malformed("truncated fixed$n")
        var v = 0L
        for (i in 0 until n) v = v or ((buf[pos + i].toLong() and 0xFF) shl (8 * i))
        pos += n
        return v
    }

    /** The next field, or null at the end. */
    fun next(): ProtoField? {
        if (!hasMore) return null
        val key = readRawVarint()
        val number = (key ushr 3).toInt()
        val type = (key and 7).toInt()
        if (number < 1 || key ushr 3 > ProtoWriter.MAX_FIELD) throw WireError.Malformed("bad field number ${key ushr 3}")
        return when (type) {
            WireType.VARINT -> ProtoField(number, type, readRawVarint(), null)
            WireType.FIXED64 -> ProtoField(number, type, readLittleEndian(8), null)
            WireType.FIXED32 -> ProtoField(number, type, readLittleEndian(4), null)
            WireType.LENGTH_DELIMITED -> {
                val len = readRawVarint()
                if (len < 0 || len > end - pos) throw WireError.Malformed("field $number: length $len beyond the message")
                val bytes = buf.copyOfRange(pos, pos + len.toInt())
                pos += len.toInt()
                ProtoField(number, type, len, bytes)
            }

            else -> throw WireError.Malformed("field $number: unsupported wire type $type")
        }
    }

    /** All fields in order. */
    fun fields(): List<ProtoField> = buildList { while (true) add(next() ?: break) }

    companion object {
        fun fields(bytes: ByteArray): List<ProtoField> = ProtoReader(bytes).fields()
    }
}

/**
 * Field lookups over a decoded message; the last occurrence of a non-repeated field wins, as in protobuf. As in
 * protobuf, an occurrence whose wire type does not fit the accessor (a number sent as bytes, a string sent as a varint)
 * is passed over like an unknown field, so one odd optional field reads as absent instead of making the whole message
 * unreadable. A decoder that needs a field throws [WireError.Malformed] naming it when it is absent.
 */
class Fields(bytes: ByteArray) {
    val all: List<ProtoField> = ProtoReader.fields(bytes)

    fun last(n: Int): ProtoField? = all.lastOrNull { it.number == n }

    fun all(n: Int): List<ProtoField> = all.filter { it.number == n }

    private fun lastNumber(n: Int): ProtoField? = all.lastOrNull { it.number == n && it.wireType != WireType.LENGTH_DELIMITED }
    private fun lastBytes(n: Int): ProtoField? = all.lastOrNull { it.number == n && it.wireType == WireType.LENGTH_DELIMITED }

    fun int(n: Int): Int? = lastNumber(n)?.asInt
    fun long(n: Int): Long? = lastNumber(n)?.varint
    fun bool(n: Int): Boolean? = lastNumber(n)?.asBool
    fun string(n: Int): String? = lastBytes(n)?.asString
    fun bytes(n: Int): ByteArray? = lastBytes(n)?.requireBytes()
    fun sint32(n: Int): Int? = lastNumber(n)?.asSint32

    /** Packed (one length-delimited run) or not; a group-free field cannot be anything else. */
    fun repeatedInts(n: Int): List<Int> = all(n).flatMap { it.packedOrSingle() }.map { it.toInt() }

    fun <T> messages(n: Int, decode: (ByteArray) -> T): List<T> =
        all(n).filter { it.wireType == WireType.LENGTH_DELIMITED }.map { decode(it.requireBytes()) }

    fun <T> message(n: Int, decode: (ByteArray) -> T): T? = lastBytes(n)?.let { decode(it.requireBytes()) }

    /** Fields not in [known], re-encoded verbatim, so a re-encode keeps what this code does not understand. */
    fun unknown(known: Set<Int>): List<ProtoField> = all.filter { it.number !in known }
}

/** Writes fields read by [ProtoReader] back unchanged. */
fun ProtoWriter.raw(field: ProtoField): ProtoWriter = when (field.wireType) {
    WireType.LENGTH_DELIMITED -> bytes(field.number, field.requireBytes())
    WireType.FIXED32 -> fixed32(field.number, field.varint.toInt())
    WireType.FIXED64 -> fixed64(field.number, field.varint)
    else -> varint(field.number, field.varint)
}
