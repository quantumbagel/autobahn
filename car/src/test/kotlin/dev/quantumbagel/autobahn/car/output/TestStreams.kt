// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import java.io.ByteArrayOutputStream

/** Synthetic H.264 parameter sets and pictures, written bit by bit; nothing here came out of an encoder. */
internal object TestStreams {
    /** Writes H.264 bit fields: fixed-width, ue(v) and se(v). */
    private class Bits {
        private val bits = ArrayList<Int>()
        fun u(n: Int, v: Int) = apply { for (i in n - 1 downTo 0) bits += (v shr i) and 1 }
        fun ue(v: Int) = apply {
            val x = v + 1
            val len = 32 - Integer.numberOfLeadingZeros(x)
            u(len - 1, 0)
            u(len, x)
        }

        fun bytes(): ByteArray {
            val out = ArrayList(bits).apply { add(1); while (size % 8 != 0) add(0) } // rbsp stop bit
            return ByteArray(out.size / 8) { i ->
                (0 until 8).fold(0) { acc, b -> (acc shl 1) or out[i * 8 + b] }.toByte()
            }
        }
    }

    fun sps(
        profile: Int,
        constraints: Int,
        level: Int,
        widthMbs: Int,
        heightMbs: Int,
        cropBottom: Int
    ): ByteArray {
        val b = Bits().u(8, profile).u(8, constraints).u(8, level).ue(0)
        if (profile == 100) b.ue(1).ue(0).ue(0).u(1, 0).u(1, 0) // chroma 4:2:0, 8-bit, no scaling matrices
        b.ue(0) // log2_max_frame_num_minus4
            .ue(2) // pic_order_cnt_type
            .ue(1) // max_num_ref_frames
            .u(1, 0) // gaps
            .ue(widthMbs - 1).ue(heightMbs - 1)
            .u(1, 1) // frame_mbs_only
            .u(1, 1) // direct_8x8
        if (cropBottom > 0) b.u(1, 1).ue(0).ue(0).ue(0).ue(cropBottom / 2) else b.u(1, 0)
        b.u(1, 0) // no VUI
        return byteArrayOf(0x67) + escape(b.bytes())
    }

    /** Emulation prevention, as an encoder writes it. */
    private fun escape(rbsp: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        var zeros = 0
        for (x in rbsp) {
            val v = x.toInt() and 0xFF
            if (zeros >= 2 && v <= 3) {
                out.write(3)
                zeros = 0
            }
            out.write(v)
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private val start = byteArrayOf(0, 0, 0, 1)
    val pps: ByteArray = byteArrayOf(0x68, 0xCE.toByte(), 0x38, 0x80.toByte())

    fun annexB(vararg nals: ByteArray): ByteArray = nals.fold(ByteArray(0)) { acc, n -> acc + start + n }

    /** SPS and PPS for a Baseline stream of 1920x1080 or 800x480. */
    fun config(width: Int, height: Int): ByteArray = when (width to height) {
        1920 to 1080 -> annexB(sps(66, 0xC0, 40, 120, 68, cropBottom = 8), pps)
        800 to 480 -> annexB(sps(66, 0x00, 31, 50, 30, 0), pps)
        else -> error("no synthetic stream for ${width}x$height")
    }

    fun picture(keyframe: Boolean): ByteArray =
        annexB(byteArrayOf(if (keyframe) 0x65 else 0x41, 0x88.toByte(), 0x84.toByte()) + ByteArray(32) { 0x55 })
}
