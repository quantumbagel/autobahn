// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import java.io.ByteArrayOutputStream

/**
 * Converts interleaved 16-bit little-endian PCM between mono and stereo and between sample rates, so a reply (a speech
 * synthesiser's 22.05 kHz mono, say) can be played into whatever format the car's media sink states (often 48 kHz stereo).
 * Pure Kotlin.
 *
 * **Quality tradeoff.** Resampling is linear interpolation between the two nearest source frames, with no low-pass filter.
 * That is plenty for speech and notification sounds and costs almost nothing, but it is not hi-fi: *up*-sampling leaves
 * faint images of the signal above the original band (harmless for speech, a slight harshness on bright music), and
 * *down*-sampling (48 kHz to 16 kHz, say) does not remove content above the new Nyquist frequency, so a bright source can
 * alias. A reply already in the car's format is passed through untouched, which is the best quality: ask the synthesiser
 * for the car's own rate when you can (`ProjectionState.audioFormats.reply`). Stereo to mono is the average of the two
 * channels; mono to stereo repeats the sample. Nothing is dithered, normalised or limited; interpolated and averaged
 * values stay between their inputs, so nothing can overflow.
 *
 * Only 16-bit PCM with one or two channels is supported (see [supports]); [create] returns null for anything else, and a
 * reply in such a format cannot be played.
 *
 * A converter is for one stream and is **not** thread-safe: feed it chunks of any size in order with [convert] (a chunk may
 * end in the middle of a frame; the rest is kept for the next call), then call [finish] once. What comes out in total does
 * not depend on how the input was chunked, and is within one frame of `input frames × toRate / fromRate`.
 */
class PcmConverter private constructor(val from: AudioConfig, val to: AudioConfig) {
    private val fromChannels = from.channels
    private val toChannels = to.channels
    private val inFrameBytes = 2 * fromChannels
    private val fromRate = from.sampleRate.toLong()
    private val toRate = to.sampleRate.toLong()
    private val identity = from == to

    private var pending = ByteArray(0) // the start of an input frame whose end has not arrived

    // Resampling position is exact: output frame n sits at source position n * fromRate / toRate (integers throughout).
    private var framesIn = 0L // converted input frames received
    private var framesOut = 0L // output frames emitted
    private val held = IntArray(toChannels) // the newest input frame, in the output channel layout

    /** Converts the next piece of the stream. May return more or fewer bytes than it was given, and may be empty. */
    fun convert(chunk: ByteArray): ByteArray {
        if (identity || chunk.isEmpty()) return chunk
        val data = if (pending.isEmpty()) chunk else pending + chunk
        val frames = data.size / inFrameBytes
        pending = data.copyOfRange(frames * inFrameBytes, data.size)
        if (frames == 0) return ByteArray(0)

        val incoming = IntArray(frames * toChannels)
        for (f in 0 until frames) {
            val at = f * inFrameBytes
            if (fromChannels == toChannels) {
                for (c in 0 until toChannels) incoming[f * toChannels + c] = sample(data, at + 2 * c)
            } else if (fromChannels == 1) {
                val m = sample(data, at)
                for (c in 0 until toChannels) incoming[f * toChannels + c] = m
            } else {
                incoming[f] = (sample(data, at) + sample(data, at + 2)) / 2
            }
        }
        return resample(incoming, frames)
    }

    /**
     * Ends the stream: emits the output frames that were waiting for a following input frame, holding the last input frame
     * to fill the tail. A trailing partial input frame is dropped. Call once; the converter is spent afterwards.
     */
    fun finish(): ByteArray {
        if (identity) return ByteArray(0)
        pending = ByteArray(0)
        if (framesIn == 0L) return ByteArray(0)
        val target = (framesIn * toRate + fromRate / 2) / fromRate
        val out = ByteArrayOutputStream()
        while (framesOut < target) {
            for (c in 0 until toChannels) put(out, held[c].toLong())
            framesOut++
        }
        return out.toByteArray()
    }

    private fun sample(data: ByteArray, at: Int): Int = (data[at + 1].toInt() shl 8) or (data[at].toInt() and 0xFF)

    private fun put(out: ByteArrayOutputStream, v: Long) {
        out.write((v and 0xFF).toInt())
        out.write(((v shr 8) and 0xFF).toInt())
    }

    /**
     * Emits every output frame whose two neighbouring input frames are known, given [count] new input frames. The frame with
     * global index g is `incoming[g - framesIn]` for g from [framesIn], and [held] for g == framesIn - 1.
     */
    private fun resample(incoming: IntArray, count: Int): ByteArray {
        val newTotal = framesIn + count
        val out = ByteArrayOutputStream()
        if (fromRate == toRate) {
            // Channel conversion only: every input frame is an output frame.
            for (f in 0 until count) for (c in 0 until toChannels) put(out, incoming[f * toChannels + c].toLong())
            framesOut += count
        } else {
            var n = framesOut
            while (true) {
                val num = n * fromRate
                val i = num / toRate
                val rem = num % toRate
                val needed = if (rem == 0L) i else i + 1
                if (needed > newTotal - 1) break
                for (c in 0 until toChannels) {
                    val a = value(i, c, incoming).toLong()
                    val v = if (rem == 0L) a else {
                        val b = value(i + 1, c, incoming).toLong()
                        a + Math.floorDiv(2 * (b - a) * rem + toRate, 2 * toRate) // round half up
                    }
                    put(out, v)
                }
                n++
            }
            framesOut = n
        }
        for (c in 0 until toChannels) held[c] = incoming[(count - 1) * toChannels + c]
        framesIn = newTotal
        return out.toByteArray()
    }

    private fun value(global: Long, channel: Int, incoming: IntArray): Int =
        if (global < framesIn) held[channel] else incoming[(global - framesIn).toInt() * toChannels + channel]

    companion object {
        /** Formats a converter can read or write: 16-bit PCM, one or two channels, a plausible sample rate. */
        fun supports(format: AudioConfig): Boolean =
            format.bitsPerSample == 16 && format.channels in 1..2 && format.sampleRate in 1_000..384_000

        /** Whether [create] succeeds for these two. */
        fun canConvert(from: AudioConfig, to: AudioConfig): Boolean = supports(from) && supports(to)

        /** A converter from [from] to [to], or null when either format is unsupported. Equal formats pass through. */
        fun create(from: AudioConfig, to: AudioConfig): PcmConverter? =
            if (canConvert(from, to)) PcmConverter(from, to) else null

        /** All of [pcm] at once. Throws [IllegalArgumentException] for an unsupported format. */
        fun convert(pcm: ByteArray, from: AudioConfig, to: AudioConfig): ByteArray {
            val c = requireNotNull(create(from, to)) { "cannot convert $from to $to" }
            return c.convert(pcm) + c.finish()
        }
    }
}

/**
 * The pieces of [this], which is PCM in [from], as PCM in [to], with the converter's tail flushed when it ends. Empty
 * pieces are not emitted. For equal formats it is [this]. Throws [IllegalArgumentException] when collected if either format
 * is unsupported (check [PcmConverter.canConvert] first).
 */
fun Flow<ByteArray>.convertPcm(from: AudioConfig, to: AudioConfig): Flow<ByteArray> {
    if (from == to) return this
    val source = this
    return flow {
        val converter = requireNotNull(PcmConverter.create(from, to)) { "cannot convert $from to $to" }
        source.collect { piece ->
            val out = converter.convert(piece)
            if (out.isNotEmpty()) emit(out)
        }
        val tail = converter.finish()
        if (tail.isNotEmpty()) emit(tail)
    }
}
