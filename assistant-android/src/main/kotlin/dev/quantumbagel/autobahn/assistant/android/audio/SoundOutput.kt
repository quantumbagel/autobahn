// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Where Talk's own sounds come out, as PCM in [SOUND_PCM]. One sound each. */
internal interface SoundOutput {
    fun start()
    suspend fun write(bytes: ByteArray)
    suspend fun drain()
    fun release(drained: Boolean)
}

internal class CarOutput(private val sink: PcmSink) : SoundOutput {
    override fun start() = sink.begin(SOUND_PCM)

    override suspend fun write(bytes: ByteArray) = sink.write(bytes)

    override suspend fun drain() = sink.drain()

    override fun release(drained: Boolean) {
        if (!drained) sink.abort()
    }
}

private const val PCM16 = AudioFormat.ENCODING_PCM_16BIT

internal class PhoneOutput : SoundOutput {
    private var track: AudioTrack? = null
    private lateinit var playout: Playout

    override fun start() {
        val rate = SOUND_PCM.sampleRate
        val mono = AudioFormat.CHANNEL_OUT_MONO
        val minimum = AudioTrack.getMinBufferSize(rate, mono, PCM16)
        check(minimum > 0)
        val audio = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setChannelMask(mono).setEncoding(PCM16).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minimum, rate / 50 * 2 * 4))
            .build()
        track = audio
        check(audio.state == AudioTrack.STATE_INITIALIZED && audio.sampleRate == rate && audio.channelCount == 1)
        playout = Playout(audio.bufferSizeInFrames, { audio.playbackHeadPosition }) { bytes, offset, size ->
            audio.write(bytes, offset, size, AudioTrack.WRITE_NON_BLOCKING)
        }
        audio.play()
        check(audio.playState == AudioTrack.PLAYSTATE_PLAYING)
    }

    override suspend fun write(bytes: ByteArray) = playout.write(bytes)

    override suspend fun drain() = playout.drain()

    override fun release(drained: Boolean) {
        val audio = track ?: return
        try {
            // stop() can keep streaming the queue. On interruption discard it; on success only padding remains.
            try {
                audio.pause()
            } finally {
                audio.flush()
            }
        } finally {
            audio.release()
        }
    }
}

/** AudioTrack reports bytes written but advances its unsigned 32-bit playback head in frames. */
internal class Playout(
    private val bufferFrames: Int,
    private val head: () -> Int,
    private val offer: (ByteArray, Int, Int) -> Int,
) {
    private var written = 0L

    suspend fun write(bytes: ByteArray) {
        check(withTimeoutOrNull(2_000) {
            var offset = 0
            while (offset < bytes.size) {
                currentCoroutineContext().ensureActive()
                val count = offer(bytes, offset, bytes.size - offset)
                check(count in 0..(bytes.size - offset) && count % 2 == 0)
                if (count == 0) delay(4)
                offset += count
            }
            written += offset / 2
            true
        } == true)
    }

    suspend fun drain() {
        val start = head().toLong()
        val pending = (written - start) and 0xffff_ffffL
        if (pending == 0L) return
        // Short replies (or tails following an underrun) may be below the device's start threshold. Prime at
        // most one buffer with silence, but wait for the head to consume the real samples, not a wall-clock guess.
        val silence = ByteArray(960)
        var padding = bufferFrames * 2
        check(withTimeoutOrNull(2_000 + bufferFrames * 1_000L / SOUND_PCM.sampleRate) {
            while (((head().toLong() - start) and 0xffff_ffffL) < pending) {
                currentCoroutineContext().ensureActive()
                val size = minOf(padding, silence.size)
                val count = if (size > 0) offer(silence, 0, size) else 0
                check(count in 0..size && count % 2 == 0)
                padding -= count
                if (count == 0) delay(4)
            }
            true
        } == true)
    }
}
