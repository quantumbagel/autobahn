// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.link.geometry.Size

/** What the encoder's sequence parameter set says (ITU-T H.264 7.3.2.1.1). [width]/[height] after cropping. */
data class SpsFacts(
    val profileIdc: Int,
    val constraintFlags: Int,
    val levelIdc: Int,
    val width: Int?,
    val height: Int?,
) {
    /** Profile 66 with constraint_set1_flag: Constrained Baseline. */
    val constrainedBaseline: Boolean get() = profileIdc == BASELINE_IDC && (constraintFlags and 0x40) != 0

    companion object {
        const val BASELINE_IDC: Int = 66
    }
}

/** Why the encoder's output must not go to the car. [detail] names what was found, for diagnostics. */
data class StreamProblem(val kind: Kind, val detail: String) {
    enum class Kind { NO_SPS, NO_PPS, UNREADABLE_SPS, NOT_BASELINE, WRONG_SIZE }
}

/**
 * Checks the codec configuration the encoder emitted before any of it is sent: the car offered H.264 Baseline at one
 * frame size, and an encoder may silently produce another profile (or pad 1080 lines to 1088 without cropping). Reads
 * Annex-B parameter sets only; pure.
 */
object StreamCheck {
    private const val NAL_SPS = 7
    private const val NAL_PPS = 8

    /** The SPS and PPS present: a configuration the car can start decoding from. */
    fun hasBoth(config: ByteArray): Boolean = nals(config).map { it.type }.let { NAL_SPS in it && NAL_PPS in it }

    /** Null when [config] can go to a car that asked for Baseline at [frame]; else the problem. */
    fun verify(config: ByteArray, frame: Size): StreamProblem? {
        val units = nals(config)
        val spsNal = units.firstOrNull { it.type == NAL_SPS }
            ?: return StreamProblem(StreamProblem.Kind.NO_SPS, "NAL types ${units.map { it.type }}")
        val sps =
            parse(spsNal.bytes) ?: return StreamProblem(StreamProblem.Kind.UNREADABLE_SPS, "${spsNal.bytes.size} bytes")
        if (sps.profileIdc != SpsFacts.BASELINE_IDC) {
            return StreamProblem(
                StreamProblem.Kind.NOT_BASELINE,
                "profile_idc ${sps.profileIdc}, level_idc ${sps.levelIdc}"
            )
        }
        if (sps.width != frame.width || sps.height != frame.height) {
            return StreamProblem(
                StreamProblem.Kind.WRONG_SIZE,
                "${sps.width}x${sps.height}, asked ${frame.width}x${frame.height}"
            )
        }
        if (units.none { it.type == NAL_PPS }) return StreamProblem(
            StreamProblem.Kind.NO_PPS,
            "NAL types ${units.map { it.type }}"
        )
        return null
    }

    /** The SPS facts of the first SPS in [config], or null. */
    fun sps(config: ByteArray): SpsFacts? = nals(config).firstOrNull { it.type == NAL_SPS }?.let { parse(it.bytes) }

    private class Nal(val type: Int, val bytes: ByteArray)

    private fun nals(data: ByteArray): List<Nal> {
        val starts = ArrayList<Int>()
        var i = 0
        while (i + 2 < data.size) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                starts += i + 3
                i += 3
            } else {
                i++
            }
        }
        return starts.mapIndexedNotNull { k, s ->
            var end = if (k + 1 < starts.size) starts[k + 1] - 3 else data.size
            while (end > s && data[end - 1].toInt() == 0) end-- // the leading zero of a four-byte start code
            if (end <= s) null else Nal(data[s].toInt() and 0x1F, data.copyOfRange(s, end))
        }
    }

    /** [nal] starts with its header byte. Null when it is too short or its fields run out. */
    private fun parse(nal: ByteArray): SpsFacts? {
        val rbsp = unescape(nal, from = 1)
        if (rbsp.size < 4) return null
        val profile = rbsp[0].toInt() and 0xFF
        val flags = rbsp[1].toInt() and 0xFF
        val level = rbsp[2].toInt() and 0xFF
        val size = try {
            dimensions(BitReader(rbsp, 3), profile)
        } catch (e: IndexOutOfBoundsException) {
            return null
        }
        return SpsFacts(profile, flags, level, size?.first, size?.second)
    }

    /** Width and height after cropping, or null for a layout this reader does not follow (scaling matrices). */
    private fun dimensions(r: BitReader, profile: Int): Pair<Int, Int>? {
        r.ue() // seq_parameter_set_id
        var chromaFormat = 1
        if (profile in HIGH_PROFILES) {
            chromaFormat = r.ue()
            if (chromaFormat == 3) r.u(1)
            r.ue() // bit_depth_luma_minus8
            r.ue() // bit_depth_chroma_minus8
            r.u(1) // qpprime_y_zero_transform_bypass_flag
            if (r.u(1) == 1) return null // seq_scaling_matrix_present_flag
        }
        r.ue() // log2_max_frame_num_minus4
        when (r.ue()) { // pic_order_cnt_type
            0 -> r.ue()
            1 -> {
                r.u(1)
                r.se()
                r.se()
                repeat(r.ue()) { r.se() }
            }
        }
        r.ue() // max_num_ref_frames
        r.u(1) // gaps_in_frame_num_value_allowed_flag
        val widthMbs = r.ue() + 1
        val heightUnits = r.ue() + 1
        val frameMbsOnly = r.u(1)
        if (frameMbsOnly == 0) r.u(1)
        r.u(1) // direct_8x8_inference_flag
        var cropX = 0
        var cropY = 0
        if (r.u(1) == 1) {
            val (unitX, unitY) = when (chromaFormat) {
                0 -> 1 to (2 - frameMbsOnly)
                1 -> 2 to 2 * (2 - frameMbsOnly)
                2 -> 2 to (2 - frameMbsOnly)
                else -> 1 to (2 - frameMbsOnly)
            }
            cropX = (r.ue() + r.ue()) * unitX
            cropY = (r.ue() + r.ue()) * unitY
        }
        return (widthMbs * 16 - cropX) to ((2 - frameMbsOnly) * heightUnits * 16 - cropY)
    }

    private val HIGH_PROFILES = setOf(100, 110, 122, 244, 44, 83, 86, 118, 128, 138, 139, 134, 135)

    /** Removes emulation-prevention bytes (00 00 03 → 00 00). */
    private fun unescape(b: ByteArray, from: Int): ByteArray {
        val out = ArrayList<Byte>(b.size)
        var zeros = 0
        for (i in from until b.size) {
            val v = b[i].toInt() and 0xFF
            if (zeros >= 2 && v == 3) {
                zeros = 0
                continue
            }
            out += b[i]
            zeros = if (v == 0) zeros + 1 else 0
        }
        return out.toByteArray()
    }

    private class BitReader(private val b: ByteArray, startByte: Int) {
        private var bit = startByte * 8

        fun u(n: Int): Int {
            var v = 0
            repeat(n) {
                val byte = b[bit / 8].toInt() and 0xFF
                v = (v shl 1) or ((byte shr (7 - bit % 8)) and 1)
                bit++
            }
            return v
        }

        fun ue(): Int {
            var zeros = 0
            while (u(1) == 0) {
                zeros++
                if (zeros > 31) throw IndexOutOfBoundsException("ue(v) too long")
            }
            return ((1 shl zeros) - 1) + u(zeros)
        }

        fun se(): Int {
            val k = ue()
            return if (k % 2 == 1) (k + 1) / 2 else -(k / 2)
        }
    }
}
