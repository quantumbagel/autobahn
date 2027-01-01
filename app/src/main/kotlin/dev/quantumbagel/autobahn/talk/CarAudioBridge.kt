// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.talk

import dev.quantumbagel.autobahn.assistant.android.audio.CarAudioSeam
import dev.quantumbagel.autobahn.assistant.android.audio.PcmFormat
import dev.quantumbagel.autobahn.assistant.android.audio.PcmSink
import dev.quantumbagel.autobahn.car.audio.ReplyOutcome
import dev.quantumbagel.autobahn.car.service.CarAudioFormats
import dev.quantumbagel.autobahn.link.message.AudioConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.consumeAsFlow
import kotlinx.coroutines.launch

/** What the car offers for audio: `CarProjection` in the app, fakes in tests. */
interface CarAudioLink {
    /** What the head unit stated in service discovery (`ProjectionState.audioFormats`). */
    val formats: CarAudioFormats

    /** Collecting opens the car microphone; cancelling closes it. Frames are in [CarAudioFormats.microphone]. */
    fun microphone(): Flow<ByteArray>

    /** Whether a reply in [source] can be played into the car (`CarProjection.canPlayReply`). */
    fun canPlay(source: AudioConfig): Boolean

    /** Plays one reply in [source], converted by `:car` to the car's format; returns when it ends, and how. */
    suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig): ReplyOutcome
}

/**
 * The assistant's car-audio seam over `:car`: microphone PCM from the car in the format the car stated, reply PCM to
 * the car's speaker through `:car`'s converting `playReply`. A car that offers no microphone gives no seam (the
 * car capture fails rather than opening the phone microphone). A reply `:car` cannot convert is not sent.
 */
class CarAudioBridge(private val link: CarAudioLink, private val scope: CoroutineScope) {
    private var cached: Pair<PcmFormat, CarAudioSeam>? = null

    /**
     * The seam for the car's microphone format now. The same object while the format stays the same, so the assistant
     * keeps its car audio port (and a reply still playing) instead of building a new one on every call; a car
     * that states another format gets a new seam. Callable from any thread.
     */
    @Synchronized
    fun seam(): CarAudioSeam? {
        val mic = link.formats.microphone ?: return null.also { cached = null }
        val format = PcmFormat(mic.sampleRate, mic.channels, mic.bitsPerSample)
        cached?.takeIf { it.first == format }?.let { return it.second }
        return CarAudioSeam(microphone = { link.microphone() }, microphoneFormat = format, replies = Sink())
            .also { cached = format to it }
    }

    /**
     * One reply at a time. [begin], [end] and [abort] come from the session (any thread), [write] from the synthesis
     * coroutine: the current channel and job are swapped under one lock, and [write] sends outside it. At most
     * [REPLY_BUFFER_CHUNKS] chunks wait for the car; a faster synthesis suspends in [write] (backpressure). When the
     * car's playback ends for any reason the channel is cancelled, so a writer never waits for a reader that is gone;
     * a chunk written after that, or after [abort], is dropped, because that reply is over.
     */
    private inner class Sink : PcmSink {
        private var channel: Channel<ByteArray>? = null
        private var job: Job? = null

        override fun begin(format: PcmFormat) {
            abort()
            val source = AudioConfig(format.sampleRate, format.bitsPerSample, format.channels)
            if (!link.canPlay(source)) return
            val c = Channel<ByteArray>(REPLY_BUFFER_CHUNKS)
            val j = scope.launch {
                // [drain] tells by it that not all of it was heard.
                if (link.play(c.consumeAsFlow(), source) !is ReplyOutcome.Completed) throw PlaybackEnded()
            }
            j.invokeOnCompletion { c.cancel(PlaybackEnded()) }
            synchronized(this) {
                channel = c
                job = j
            }
        }

        override suspend fun write(chunk: ByteArray) {
            val c = synchronized(this) { channel } ?: return
            try {
                c.send(chunk.copyOf())
            } catch (e: ClosedSendChannelException) {
                // Ended or aborted meanwhile: this reply is over.
            } catch (e: PlaybackEnded) {
                // The car's playback ended (stopped, failed, or the session went): this reply is over.
            }
        }

        override fun end() {
            synchronized(this) { channel.also { channel = null } }?.close()
        }

        override suspend fun drain() {
            val (c, j) = synchronized(this) { channel to job }
            // Waking up the mic when the last packet was only enqueued can feed our own reply back into Talk.
            check(c != null && j != null && c.close()) { "Car reply unavailable" }
            j.join()
            check(!j.isCancelled) { "Car reply interrupted" }
            synchronized(this) {
                if (job === j) {
                    job = null
                    channel = null
                }
            }
        }

        override fun abort() {
            val (c, j) = synchronized(this) { (channel to job).also { channel = null; job = null } }
            c?.close()
            j?.cancel()
        }
    }

    /** Why a reply's channel was cancelled: its playback ended. Never the writer's own cancellation. */
    private class PlaybackEnded : CancellationException("the car's playback of this reply ended")

    companion object {
        /** Reply chunks that may wait for the car (a few seconds of speech at the usual 20-40 ms per chunk). */
        const val REPLY_BUFFER_CHUNKS: Int = 64
    }
}
