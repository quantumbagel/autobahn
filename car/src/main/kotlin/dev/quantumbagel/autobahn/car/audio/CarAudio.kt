// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.audio

import dev.quantumbagel.autobahn.car.output.CarResources
import dev.quantumbagel.autobahn.link.message.AudioConfig
import dev.quantumbagel.autobahn.link.session.AudioResult
import dev.quantumbagel.autobahn.link.session.CarEvent
import dev.quantumbagel.autobahn.link.session.CarSession
import dev.quantumbagel.autobahn.link.session.MicrophoneResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference

enum class InterruptReason { NEWER_REPLY, FOCUS_LOST, STOPPED, SESSION_ENDED }

sealed interface ReplyOutcome {
    data class Completed(val bytes: Long) : ReplyOutcome
    data class Interrupted(val reason: InterruptReason, val bytesSent: Long) : ReplyOutcome

    /** The car did not grant audio focus (or the session has no audio sink). Nothing was sent. */
    data object Refused : ReplyOutcome

    /** No car session is running. */
    data object NoSession : ReplyOutcome
}

class ReplyInterrupted(val reason: InterruptReason) : CancellationException("reply interrupted: $reason")

/** The one stream to the car's speakers, which the apps' sound can hold for hours and a reply only borrows. */
class CarSpeakers {
    /** The apps' sound has them. A reply then neither asks for them nor gives them back. */
    @Volatile
    var held: Boolean = false

    /** Where the held stream is, which must not go back in time. */
    @Volatile
    var micros: Long = 0

    /** What a reply says while the apps' sound has the speakers. It is laid over that, piece by piece, as it goes out. */
    private val over = Channel<ByteArray>(WAITING)

    /** Waits for its turn. False: the speakers went away meanwhile. */
    suspend fun layOver(piece: ByteArray): Boolean {
        while (held) {
            if (over.trySend(piece).isSuccess) return true
            delay(5)
        }
        return false
    }

    /** All of it went out. False: the speakers went away before. */
    suspend fun laidOver(): Boolean {
        while (!over.isEmpty) if (held) delay(5) else return false
        return true
    }

    fun silence() {
        while (over.tryReceive().isSuccess) Unit
    }

    /** [apps] with the next piece of a reply over it, if there is one. Both are 16-bit. */
    fun mixInto(apps: ByteArray) {
        val reply = over.tryReceive().getOrNull() ?: return
        for (i in 0 until minOf(apps.size, reply.size) - 1 step 2) {
            val sum = (sample(apps, i) + sample(reply, i)).coerceIn(-32_768, 32_767)
            apps[i] = sum.toByte()
            apps[i + 1] = (sum shr 8).toByte()
        }
    }

    private fun sample(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or (b[at + 1].toInt() shl 8)

    companion object {
        /** Pieces of a reply that wait: enough never to run dry, little enough to stop at once. */
        private const val WAITING = 4

        /** Frames in one message. With less than half of it a Honda Accord of 2026 stopped confirming after half a second. */
        const val PIECE_FRAMES = 2_048
    }
}

/**
 * Reply/playback audio to the car: PCM in the car's media-sink [format] is sent on the session's audio sink after audio
 * focus is granted, honouring its acknowledgement window; once the car has had time to play what it buffered, the stream
 * is stopped and focus released. A reply that is
 * in another 16-bit mono or stereo PCM format is converted first (`play(pcm, source)`, see [PcmConverter] for the quality
 * tradeoff); one that is already in [format] is sent as it is. One reply at a time: a new reply interrupts the old one
 * (which ends as `Interrupted(NEWER_REPLY)` after its stream is stopped), and so do focus loss, [stop] and the session
 * ending. Byte counts in [ReplyOutcome] are of what was sent to the car, in the car's format.
 */
class CarReplyAudio(
    private val session: CarSession,
    private val scope: CoroutineScope,
    val format: AudioConfig?,
    private val speakers: CarSpeakers = CarSpeakers(),
    private val nanos: () -> Long = System::nanoTime,
) {
    private class Reply(val job: Job, val reason: AtomicReference<InterruptReason?>) {
        /** The car gave this reply focus. Until then a loss is its answer to a request, and the session may ask once more. */
        @Volatile
        var hasFocus = false

        fun interrupt(r: InterruptReason) {
            reason.compareAndSet(null, r)
            job.cancel(ReplyInterrupted(r))
        }
    }

    private val lock = Mutex()

    @Volatile
    private var current: Reply? = null
    private var closed = false

    /** Our own focus release, waiting for the car's answer (a loss notification that is not an interruption). */
    @Volatile
    private var releasePending: CompletableDeferred<Unit>? = null

    @Volatile
    private var releasedAt = 0L
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    suspend fun play(pcm: ByteArray): ReplyOutcome = play(flowOf(pcm))

    /** [pcm] is in [source] (16-bit, mono or stereo, any rate); it is converted to the car's format when that differs. */
    suspend fun play(pcm: ByteArray, source: AudioConfig): ReplyOutcome = play(flowOf(pcm), source)

    /** Whether a reply in [source] can be played: the car has a media sink and the formats convert (or already match). */
    fun canPlay(source: AudioConfig): Boolean {
        val f = format ?: return false
        return source == f || PcmConverter.canConvert(source, f)
    }

    /** Plays [pcm] (any chunking; it is re-cut into messages of [CarSpeakers.PIECE_FRAMES]) already in the car's format. */
    suspend fun play(pcm: Flow<ByteArray>): ReplyOutcome = play(pcm, null)

    /**
     * Plays [pcm] given in [source] (or already in the car's format when null), converted to the car's format when it
     * differs. [ReplyOutcome.Refused] when the car has no media sink or [source] cannot be converted ([canPlay]); nothing is
     * sent then and audio focus is not even asked for. Returns when done or interrupted.
     */
    suspend fun play(pcm: Flow<ByteArray>, source: AudioConfig?): ReplyOutcome {
        val outcome = CompletableDeferred<ReplyOutcome>()
        val reason = AtomicReference<InterruptReason?>(null)
        val reply = lock.withLock {
            if (closed) return ReplyOutcome.NoSession
            current?.let {
                it.interrupt(InterruptReason.NEWER_REPLY)
                it.job.join()
            }
            // Let the answer to the previous release arrive first, so it is not taken as this reply's focus loss.
            releasePending?.let { withTimeoutOrNull(RELEASE_ANSWER_MILLIS) { it.await() } }
            releasePending = null
            Reply(scope.launch(start = CoroutineStart.LAZY) { run(pcm, source, outcome, reason) }, reason).also {
                current = it
                it.job.start()
            }
        }
        try {
            reply.job.join()
        } catch (e: CancellationException) {
            reply.interrupt(InterruptReason.STOPPED)
            throw e
        }
        if (!outcome.isCompleted) outcome.complete(ReplyOutcome.Interrupted(reason.get() ?: InterruptReason.STOPPED, 0))
        return outcome.await()
    }

    private suspend fun run(
        pcm: Flow<ByteArray>,
        source: AudioConfig?,
        outcome: CompletableDeferred<ReplyOutcome>,
        reason: AtomicReference<InterruptReason?>,
    ) {
        var sent = 0L
        var started = false
        CarResources.replies.incrementAndGet()
        _playing.value = true
        try {
            val f = format
            if (f == null || (source != null && !canPlay(source)) || !session.startAudio()) {
                outcome.complete(ReplyOutcome.Refused)
                return
            }
            val converted = if (source == null) pcm else pcm.convertPcm(source, f)
            started = true
            val frameBytes = (f.bitsPerSample / 8).coerceAtLeast(1) * f.channels.coerceAtLeast(1)
            val bytesPerSecond = f.sampleRate.toLong() * frameBytes
            val chunk = CarSpeakers.PIECE_FRAMES * frameBytes
            val mixed = speakers.held
            val base = System.nanoTime() / 1_000
            var playedAt = nanos()
            converted.collect { block ->
                var at = 0
                while (at < block.size) {
                    val end = minOf(block.size, at + chunk)
                    val piece = block.copyOfRange(at, end)
                    if (mixed) {
                        if (!speakers.layOver(piece)) throw ReplyInterrupted(InterruptReason.FOCUS_LOST)
                        sent += piece.size
                        at = end
                        continue
                    }
                    // Whatever the car has already is heard, also after a stop.
                    val ahead = (playedAt - nanos()) / 1_000_000 - AHEAD_MILLIS
                    if (ahead > 0) delay(ahead)
                    val ts = base + sent * 1_000_000 / bytesPerSecond
                    when (session.offerAudio(piece, ts)) {
                        AudioResult.Sent -> {
                            sent += piece.size
                            playedAt = maxOf(playedAt, nanos()) + piece.size * 1_000_000_000L / bytesPerSecond
                        }

                        AudioResult.NotStarted -> throw ReplyInterrupted(InterruptReason.FOCUS_LOST)
                        AudioResult.SessionEnded -> throw ReplyInterrupted(InterruptReason.SESSION_ENDED)
                    }
                    at = end
                }
            }
            // Packets go out faster than they are heard. Stopping now would cut the end off, and whoever waits for this
            // reply to open the microphone would let it hear the rest.
            if (mixed && !speakers.laidOver()) throw ReplyInterrupted(InterruptReason.FOCUS_LOST)
            if (sent > 0) delay((playedAt - nanos()).coerceAtLeast(0) / 1_000_000 + CAR_BUFFER_MILLIS)
            outcome.complete(ReplyOutcome.Completed(sent))
        } catch (e: CancellationException) {
            // Our own throw (focus lost, session ended) or a cancellation with a recorded reason.
            val r = reason.get() ?: (e as? ReplyInterrupted)?.reason ?: InterruptReason.STOPPED
            outcome.complete(ReplyOutcome.Interrupted(r, sent))
            if (e !is ReplyInterrupted || reason.get() != null) throw e
        } finally {
            speakers.silence()
            val giveBack = !speakers.held
            if (started && giveBack) {
                releasedAt = System.nanoTime()
                releasePending = CompletableDeferred()
            }
            if (giveBack) session.stopAudio()
            _playing.value = false
            CarResources.replies.decrementAndGet()
        }
    }

    /**
     * The car changed our audio focus. A loss right after our own release is its answer, not an interruption. Neither is one before
     * it gave the reply focus: [CarSession.startAudio] says how that ends.
     */
    fun onFocusChange(gained: Boolean) {
        val reply = current
        if (gained) {
            reply?.hasFocus = true
            return
        }
        val pending = releasePending
        val recent = System.nanoTime() - releasedAt < RELEASE_ANSWER_MILLIS * 1_000_000
        if (pending != null && !pending.isCompleted && recent) {
            pending.complete(Unit)
            return
        }
        if (reply?.hasFocus == true) reply.interrupt(InterruptReason.FOCUS_LOST)
    }

    fun stop() {
        current?.interrupt(InterruptReason.STOPPED)
    }

    /** Teardown: stop and wait until the stream is stopped. */
    suspend fun close() {
        lock.withLock {
            closed = true
            val r = current ?: return
            r.interrupt(InterruptReason.SESSION_ENDED)
            r.job.join()
            current = null
        }
    }

    private companion object {
        const val RELEASE_ANSWER_MILLIS = 500L

        /** Enough to get over a hiccup. */
        const val AHEAD_MILLIS = 250L

        /** Time a car may hold audio before its speakers play it. A guess on the safe side, not measured on a car. */
        const val CAR_BUFFER_MILLIS = 200L
    }
}

/** One block of microphone PCM from the car, in the car's microphone [format]. */
class MicFrame(val timestampMicros: Long, val pcm: ByteArray, val format: AudioConfig?) {
    override fun toString(): String = "MicFrame(${pcm.size} B at $timestampMicros µs)"
}

class CarMicrophoneException(val result: MicrophoneResult) : Exception("the car's microphone did not open: $result")

/**
 * The car's microphone as a cold [Flow]: collecting asks the car to open it; frames arrive until the collector stops,
 * the car closes it, the user presses Stop, the cable is pulled or the session fails, and then it is closed. A refusal
 * fails the flow with [CarMicrophoneException]. A newer [open] supersedes an older one (the older flow completes; the
 * microphone stays open for the newer). Nothing here ever reopens it by itself.
 */
class CarMicrophone(private val session: CarSession) {
    private val active = AtomicReference<Channel<CarEvent>?>(null)

    /** Called by the session owner for microphone audio, microphone closed and session ended events. */
    fun deliver(event: CarEvent) {
        active.get()?.trySend(event)
    }

    val isOpen: Boolean get() = active.get() != null

    fun open(): Flow<MicFrame> = channelFlow {
        // Bounded: a car that sends audio faster than the collector takes it loses the oldest frames, not memory.
        val inbox = Channel<CarEvent>(MIC_BACKLOG, BufferOverflow.DROP_OLDEST)
        synchronized(active) { active.getAndSet(inbox) }?.trySend(CarEvent.MicrophoneClosed(SUPERSEDED))
        CarResources.microphones.incrementAndGet()
        try {
            when (val r = session.openMicrophone()) {
                is MicrophoneResult.Opened -> Unit
                MicrophoneResult.SessionEnded -> return@channelFlow
                else -> throw CarMicrophoneException(r)
            }
            for (e in inbox) {
                when (e) {
                    is CarEvent.MicrophoneAudio -> send(MicFrame(e.timestampMicros, e.pcm, e.format))
                    is CarEvent.MicrophoneClosed, is CarEvent.Ended -> break
                    else -> Unit
                }
            }
        } finally {
            inbox.close()
            // In one step, or it could close the microphone a newer listener has just asked for.
            synchronized(active) { if (active.compareAndSet(inbox, null)) session.closeMicrophone() }
            CarResources.microphones.decrementAndGet()
        }
    }

    /** Teardown: end whatever flow is open (the session closes the microphone itself as it ends). */
    fun close(reason: String = "session ended") {
        active.get()?.trySend(CarEvent.MicrophoneClosed(reason))
    }

    private companion object {
        const val SUPERSEDED = "superseded by a newer microphone request"

        /** About five seconds of 20 ms frames. */
        const val MIC_BACKLOG = 256
    }
}
