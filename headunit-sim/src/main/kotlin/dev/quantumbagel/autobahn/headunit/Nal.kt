// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.headunit

/** One H.264 NAL unit: its type (low five bits of the first byte) and its bytes without the start code. */
class NalUnit(val type: Int, val bytes: ByteArray) {
    override fun toString(): String = "NAL($type, ${bytes.size} B)"
}

/** Splits Annex-B byte streams on 3- or 4-byte start codes. No pixel decoding: types are what the simulator reads. */
object Nal {
    const val SLICE: Int = 1
    const val IDR: Int = 5
    const val SEI: Int = 6
    const val SPS: Int = 7
    const val PPS: Int = 8

    fun split(stream: ByteArray): List<NalUnit> {
        val starts = ArrayList<Pair<Int, Int>>() // (start code position, payload start)
        var i = 0
        while (i + 2 < stream.size) {
            if (stream[i].toInt() == 0 && stream[i + 1].toInt() == 0) {
                if (stream[i + 2].toInt() == 1) {
                    starts += i to i + 3
                    i += 3
                    continue
                }
                if (i + 3 < stream.size && stream[i + 2].toInt() == 0 && stream[i + 3].toInt() == 1) {
                    starts += i to i + 4
                    i += 4
                    continue
                }
            }
            i++
        }
        return starts.mapIndexedNotNull { n, (_, from) ->
            val to = if (n + 1 < starts.size) starts[n + 1].first else stream.size
            if (from >= to) null else NalUnit(stream[from].toInt() and 0x1F, stream.copyOfRange(from, to))
        }
    }

    /** User-data-unregistered SEI payloads (type 5) after their 16-byte UUID, from single-byte-sized SEI messages. */
    fun userData(units: List<NalUnit>): List<ByteArray> = units.filter { it.type == SEI }.mapNotNull { u ->
        val b = u.bytes
        if (b.size < 3 || (b[1].toInt() and 0xFF) != 5) return@mapNotNull null
        val size = b[2].toInt() and 0xFF
        if (size < 16 || 3 + size > b.size) return@mapNotNull null
        b.copyOfRange(3 + 16, 3 + size)
    }
}
