// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Bundle
import android.view.Surface
import dev.quantumbagel.autobahn.link.geometry.Size

/**
 * Reads `MediaCodecList` into [EncoderCandidate]s for one frame size: size (with the codec's alignment), frame rates,
 * Baseline and Constrained Baseline levels, VBR/CBR. Aliases are left out (the same codec under a second name). Public
 * SDK only.
 */
object EncoderProbe {
    const val MIME: String = MediaFormat.MIMETYPE_VIDEO_AVC

    fun candidates(frame: Size): List<EncoderCandidate> =
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { it.isEncoder && !it.isAlias && it.supportedTypes.any { t -> t.equals(MIME, ignoreCase = true) } }
            .mapNotNull { info ->
                val caps = runCatching { info.getCapabilitiesForType(MIME) }.getOrNull() ?: return@mapNotNull null
                val vc = caps.videoCapabilities ?: return@mapNotNull null
                val supportsSize = vc.isSizeSupported(frame.width, frame.height)
                val fps = if (!supportsSize) emptySet() else listOf(30, 60).filter { r ->
                    val rateOk = runCatching { vc.areSizeAndRateSupported(frame.width, frame.height, r.toDouble()) }
                        .getOrDefault(false)
                    val points = vc.supportedPerformancePoints
                    val pointOk = points.isNullOrEmpty() ||
                            points.any {
                                it.covers(
                                    MediaCodecInfo.VideoCapabilities.PerformancePoint(
                                        frame.width,
                                        frame.height,
                                        r
                                    )
                                )
                            }
                    rateOk && pointOk
                }.toSet()
                fun levels(profile: Int) = caps.profileLevels.filter { it.profile == profile }
                val baseline = levels(MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline)
                val constrained = levels(MediaCodecInfo.CodecProfileLevel.AVCProfileConstrainedBaseline)
                val enc = caps.encoderCapabilities
                EncoderCandidate(
                    name = info.name,
                    hardware = info.isHardwareAccelerated,
                    supportsSize = supportsSize,
                    supportedFps = fps,
                    bitrateRange = vc.bitrateRange.lower..vc.bitrateRange.upper,
                    baselineSupported = baseline.isNotEmpty(),
                    maxBaselineLevel = baseline.mapNotNull { AvcLevel.ofMediaCodec(it.level) }.maxOrNull(),
                    constrainedBaselineSupported = constrained.isNotEmpty(),
                    maxConstrainedBaselineLevel = constrained.mapNotNull { AvcLevel.ofMediaCodec(it.level) }.maxOrNull(),
                    vbrSupported = enc?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR) ?: true,
                    cbrSupported = enc?.isBitrateModeSupported(MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR) ?: true,
                    widthAlignment = vc.widthAlignment,
                    heightAlignment = vc.heightAlignment,
                )
            }
}

/** A started H.264 encoder with an input [surface] for the virtual display. */
class CarEncoder private constructor(
    val codec: MediaCodec,
    val surface: Surface,
    val attempt: EncoderAttempt,
    /** Attempts that were refused before this one, with the reason (for diagnostics). */
    val refused: List<Pair<EncoderAttempt, String>>,
) {
    @Volatile
    private var released = false

    fun requestSyncFrame() {
        if (released) return
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
    }

    /** What the running codec is asked for now, bits a second. */
    @Volatile
    var bitrate: Int = attempt.bitrate
        private set

    /** Another bitrate from the next pictures on, without a new codec. One that ignores it goes on as it is. */
    fun changeBitrate(bitsPerSecond: Int) {
        if (released || bitsPerSecond == bitrate) return
        runCatching { codec.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, bitsPerSecond) }) }
            .onSuccess { bitrate = bitsPerSecond }
    }

    /** Stops and releases the codec, then its input surface. Idempotent. Call after the output pump has ended. */
    fun release() {
        if (released) return
        released = true
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { surface.release() }
        CarResources.encoders.decrementAndGet()
    }

    /** No encoder offers Baseline, or every Baseline configuration was refused (or produced another profile). */
    class NoEncoderException(val refused: List<Pair<EncoderAttempt, String>>) :
        OutputFailure("no H.264 encoder accepted a Baseline configuration (${refused.size} tried)")

    companion object {
        fun format(a: EncoderAttempt): MediaFormat =
            MediaFormat.createVideoFormat(EncoderProbe.MIME, a.width, a.height).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, a.bitrate)
                setInteger(MediaFormat.KEY_FRAME_RATE, a.fps)
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, a.keyframeSeconds)
                // The display can draw at 60 Hz; the encoder keeps at most fps of those. Autobahn's tail redraw makes sure
                // the last change of a burst is still encoded.
                setFloat(MediaFormat.KEY_MAX_FPS_TO_ENCODER, a.fps.toFloat())
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_PROFILE, a.profile)
                a.level?.let { setInteger(MediaFormat.KEY_LEVEL, it.mediaCodecValue) }
                a.bitrateMode?.let { setInteger(MediaFormat.KEY_BITRATE_MODE, it) }
            }

        /**
         * Tries [attempts] in order; the first that configures and starts, and whose output format does not name a
         * profile other than Baseline, wins (the emitted parameter sets are checked again in the pump, [StreamCheck]).
         * Blocking: call off the main thread.
         */
        fun create(attempts: List<EncoderAttempt>): CarEncoder {
            val refused = ArrayList<Pair<EncoderAttempt, String>>()
            for (a in attempts) {
                var codec: MediaCodec? = null
                var surface: Surface? = null
                try {
                    codec = MediaCodec.createByCodecName(a.codecName)
                    codec.configure(format(a), null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val said = codec.outputFormat.getInteger(MediaFormat.KEY_PROFILE, a.profile)
                    if (said !in EncoderPlanner.BASELINE_PROFILES) {
                        refused += a to "output format names profile $said"
                        runCatching { codec.release() }
                        continue
                    }
                    surface = codec.createInputSurface()
                    codec.start()
                    CarResources.encoders.incrementAndGet()
                    return CarEncoder(codec, surface, a, refused.toList())
                } catch (e: Exception) {
                    refused += a to "${e.javaClass.simpleName}: ${e.message}"
                    runCatching { surface?.release() }
                    runCatching { codec?.release() }
                }
            }
            throw NoEncoderException(refused)
        }
    }
}

/**
 * Why the car picture could not be made on this phone (not a fault of the car): no encoder could be configured for a
 * Baseline stream, or what it produced is not a stream the car asked for ([StreamRejected]).
 */
sealed class OutputFailure(message: String) : Exception(message)

/** The encoder ran but its parameter sets are not what the car asked for; nothing of it was sent. */
class StreamRejected(val encoder: String, val problem: StreamProblem) :
    OutputFailure("$encoder produced a stream the car's decoder may reject: ${problem.kind} (${problem.detail})")
