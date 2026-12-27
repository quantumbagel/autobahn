// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.link.geometry.Size

/** H.264 levels by macroblock limits (ITU-T H.264 Table A-1). [mediaCodecValue] = `MediaCodecInfo.CodecProfileLevel`. */
enum class AvcLevel(val label: String, val mediaCodecValue: Int, val maxFrameMbs: Int, val maxMbPerSecond: Int) {
    L3("3", 0x100, 1_620, 40_500),
    L31("3.1", 0x200, 3_600, 108_000),
    L32("3.2", 0x400, 5_120, 216_000),
    L4("4", 0x800, 8_192, 245_760),
    L41("4.1", 0x1000, 8_192, 245_760),
    L42("4.2", 0x2000, 8_704, 522_240),
    L5("5", 0x4000, 22_080, 589_824),
    L51("5.1", 0x8000, 36_864, 983_040),
    L52("5.2", 0x10000, 36_864, 2_073_600),
    ;

    companion object {
        fun ofMediaCodec(value: Int): AvcLevel? = entries.firstOrNull { it.mediaCodecValue == value }
    }
}

/** What the phone's encoder list says about one H.264 encoder for the frame in question (probed on Android). */
data class EncoderCandidate(
    val name: String,
    val hardware: Boolean,
    /** `VideoCapabilities.isSizeSupported` for the exact frame (it includes the codec's width and height alignment). */
    val supportsSize: Boolean,
    /** Of the rates asked about (30, 60), those the codec says it can do at this size; empty = it would not say. */
    val supportedFps: Set<Int>,
    val bitrateRange: IntRange,
    val baselineSupported: Boolean,
    val maxBaselineLevel: AvcLevel?,
    /** Constrained Baseline offered (`AVCProfileConstrainedBaseline`, API 27+ reporting). */
    val constrainedBaselineSupported: Boolean = false,
    val maxConstrainedBaselineLevel: AvcLevel? = null,
    /** `EncoderCapabilities.isBitrateModeSupported` for VBR and CBR. An encoder with neither ignores the bitrate. */
    val vbrSupported: Boolean = true,
    val cbrSupported: Boolean = true,
    /** The codec's alignment, for diagnostics (a 1080-line frame needs a height alignment of 8 or less). */
    val widthAlignment: Int = 2,
    val heightAlignment: Int = 2,
)

data class EncoderRequest(
    val frame: Size,
    /** The rate the head unit's chosen video configuration advertises. */
    val headUnitFps: Int,
    /** 60 fps only when the head unit offers it, this is true, and the codec says it can. */
    val allowSixty: Boolean = true,
    val keyframeSeconds: Float = 2f,
    /** The phone is too warm: at most 30 fps, at [EncoderPlanner.SLOWER_SHARE] of that rate's bitrate. */
    val slower: Boolean = false,
)

/**
 * One concrete configuration to try, in order. [profile] is always a Baseline profile (constrained or not); a null
 * [level] lets the codec pick the level for that profile; a null [bitrateMode] keeps the codec's default mode.
 */
data class EncoderAttempt(
    val codecName: String,
    val width: Int,
    val height: Int,
    val fps: Int,
    val bitrate: Int,
    val keyframeSeconds: Float,
    val profile: Int,
    val level: AvcLevel?,
    val bitrateMode: Int? = null,
    val hardware: Boolean = false,
    /** The most this codec says it takes. */
    val maxBitrate: Int = EncoderPlanner.MAX_BITRATE,
) {
    val profileName: String
        get() = when (profile) {
            EncoderPlanner.AVC_PROFILE_CONSTRAINED_BASELINE -> "constrained-baseline"
            EncoderPlanner.AVC_PROFILE_BASELINE -> "baseline"
            else -> "profile-$profile"
        }

    override fun toString(): String =
        "$codecName ${if (hardware) "hw" else "sw"} ${width}x$height@$fps ${bitrate / 1000} kbit/s key ${keyframeSeconds}s " +
                "$profileName level=${level?.label ?: "auto"}${if (bitrateMode == EncoderPlanner.BITRATE_MODE_CBR) " cbr" else ""}"
}

/**
 * Chooses encoder settings and the fallback ladder as a pure function. The car's display offers H.264 **Baseline**
 * only, so every attempt names a Baseline profile: Constrained Baseline first where the encoder offers it (what a
 * Baseline decoder is sure to take), then Baseline; the fallback only drops the level (letting the codec pick one for
 * that profile), then the frame rate, never the profile. An encoder that offers no Baseline is not tried; none left is
 * a typed failure ([CarEncoder.NoEncoderException]) rather than a stream the car may not decode. What the encoder then
 * really produced is checked as well ([StreamCheck]).
 *
 * Encoders are ranked by capability for the exact frame: the size supported (alignment included), a usable bitrate
 * mode (VBR or CBR; CBR is asked for only from an encoder without VBR), hardware before software, the wanted frame
 * rate supported, then the platform's order. Level from the frame's macroblock rate, capped by the encoder's; 30 fps
 * unless 60 is offered, allowed and supported; about 6 Mbit/s for 1080p30 scaled by pixel rate; a keyframe every 2 s.
 * "Repeat previous frame" is never set (one encoder family repeats forever); Autobahn redraws on its own instead.
 */
object EncoderPlanner {
    const val AVC_PROFILE_BASELINE: Int = 1
    const val AVC_PROFILE_CONSTRAINED_BASELINE: Int = 0x10000
    const val BITRATE_MODE_CBR: Int = 2
    const val BASE_BITRATE: Int = 6_000_000
    const val MIN_BITRATE: Int = 1_000_000
    const val MAX_BITRATE: Int = 12_000_000

    /** Of the usual bitrate, while the picture is held back for heat. */
    const val SLOWER_SHARE: Double = 0.6

    /** Profiles a stream for the car may carry (checked in the encoder's output format). */
    val BASELINE_PROFILES: Set<Int> = setOf(AVC_PROFILE_BASELINE, AVC_PROFILE_CONSTRAINED_BASELINE)

    fun macroblocks(frame: Size): Int = ((frame.width + 15) / 16) * ((frame.height + 15) / 16)

    fun levelFor(frame: Size, fps: Int): AvcLevel? {
        val mbs = macroblocks(frame)
        val rate = mbs.toLong() * fps
        return AvcLevel.entries.firstOrNull { mbs <= it.maxFrameMbs && rate <= it.maxMbPerSecond }
    }

    fun bitrateFor(frame: Size, fps: Int): Int {
        val scaled = BASE_BITRATE.toLong() * frame.width * frame.height * fps / (1920L * 1080 * 30)
        return scaled.coerceIn(MIN_BITRATE.toLong(), MAX_BITRATE.toLong()).toInt()
    }

    fun wantedFps(request: EncoderRequest): Int = when {
        request.allowSixty && !request.slower && request.headUnitFps >= 60 -> 60
        request.headUnitFps in 1..29 -> request.headUnitFps
        else -> 30
    }

    fun attempts(request: EncoderRequest, candidates: List<EncoderCandidate>): List<EncoderAttempt> {
        val wanted = wantedFps(request)
        val rates = if (wanted > 30) listOf(wanted, 30) else listOf(wanted)
        val sixtyLevel = levelFor(request.frame, 60)
        fun fitsSixty(level: AvcLevel?): Boolean = sixtyLevel != null && (level == null || level >= sixtyLevel)
        fun canUseSixty(c: EncoderCandidate) = c.supportsSize && 60 in c.supportedFps && (
                c.baselineSupported && fitsSixty(c.maxBaselineLevel) ||
                        c.constrainedBaselineSupported && fitsSixty(c.maxConstrainedBaselineLevel)
                )

        val ordered = candidates.withIndex()
            .filter { it.value.baselineSupported || it.value.constrainedBaselineSupported }
            .sortedWith(
                compareByDescending<IndexedValue<EncoderCandidate>> { it.value.supportsSize }
                    .thenByDescending { it.value.vbrSupported || it.value.cbrSupported }
                    .thenByDescending { it.value.hardware }
                    .thenByDescending { if (wanted == 60) canUseSixty(it.value) else it.value.supportedFps.isEmpty() || wanted in it.value.supportedFps }
                    .thenBy { it.index },
            )
            .map { it.value }
        val out = LinkedHashSet<EncoderAttempt>()
        for (c in ordered) {
            val mode = if (!c.vbrSupported && c.cbrSupported) BITRATE_MODE_CBR else null
            val profiles = buildList {
                if (c.constrainedBaselineSupported) add(AVC_PROFILE_CONSTRAINED_BASELINE to c.maxConstrainedBaselineLevel)
                if (c.baselineSupported) add(AVC_PROFILE_BASELINE to c.maxBaselineLevel)
            }
            for (fps in rates) {
                // Only the 30 fps fallback may probe a codec that did not report its rates.
                if (fps == 60 && !canUseSixty(c)) continue
                val usual = bitrateFor(request.frame, fps)
                val bitrate = (if (request.slower) (usual * SLOWER_SHARE).toInt().coerceAtLeast(MIN_BITRATE) else usual)
                    .coerceIn(c.bitrateRange.first, c.bitrateRange.last)
                val ideal = levelFor(request.frame, fps)
                for ((profile, max) in profiles) {
                    if (fps == 60 && !fitsSixty(max)) continue
                    val level = when {
                        ideal == null -> null
                        max != null && ideal > max -> max
                        else -> ideal
                    }

                    fun attempt(lvl: AvcLevel?) = EncoderAttempt(
                        c.name, request.frame.width, request.frame.height, fps, bitrate, request.keyframeSeconds,
                        profile, lvl, mode, c.hardware, c.bitrateRange.last,
                    )
                    if (level != null) out += attempt(level)
                    out += attempt(null)
                }
            }
        }
        return out.toList()
    }
}
