// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.link.wireless

import dev.quantumbagel.autobahn.link.wire.ProtoWriter
import dev.quantumbagel.autobahn.link.wire.WireType
import java.net.ProtocolException
import java.nio.charset.CharacterCodingException

/** A bounded view over a single WPP payload. Only the first [singular] tags are used and must be unique.
 * Unlike the general session reader, never narrow or wrap a peer's integer before checking it. */
internal class WppFields(private val bytes: ByteArray, singular: Int) {
    private class Field(val type: Int, val value: Long, val offset: Int)

    private val fields = arrayOfNulls<Field>(singular + 1)
    private var cursor = 0

    init {
        while (cursor < bytes.size) {
            val tag = varint()
            val number = tag ushr 3
            if (number !in 1L..ProtoWriter.MAX_FIELD.toLong()) malformed()
            val type = (tag and 7).toInt()
            val value = when (type) {
                WireType.VARINT, WireType.LENGTH_DELIMITED -> varint()
                WireType.FIXED32 -> 4L
                WireType.FIXED64 -> 8L
                else -> malformed()
            }
            if (number <= singular) {
                val index = number.toInt()
                if (fields[index] != null) malformed()
                fields[index] = Field(type, value, cursor)
            }
            if (type != WireType.VARINT) {
                if (value < 0 || value > bytes.size - cursor) malformed()
                cursor += value.toInt()
            }
        }
    }

    private fun varint(): Long {
        var result = 0L
        for (shift in 0..63 step 7) {
            if (cursor == bytes.size) malformed()
            val b = bytes[cursor++].toInt() and 255
            if (shift == 63 && b > 1) malformed()
            result = result or ((b and 127).toLong() shl shift)
            if (b < 128) return result
        }
        malformed()
    }

    fun number(index: Int): Long? {
        val field = fields[index] ?: return null
        if (field.type != WireType.VARINT) malformed()
        return field.value
    }

    fun text(index: Int, size: IntRange): String? {
        val field = fields[index] ?: return null
        if (field.type != WireType.LENGTH_DELIMITED || field.value.toInt() !in size) malformed()
        return try {
            bytes.decodeToString(field.offset, field.offset + field.value.toInt(), throwOnInvalidSequence = true)
        } catch (_: CharacterCodingException) {
            malformed()
        }
    }

    private fun malformed(): Nothing = throw ProtocolException("Malformed wireless setup field")
}
