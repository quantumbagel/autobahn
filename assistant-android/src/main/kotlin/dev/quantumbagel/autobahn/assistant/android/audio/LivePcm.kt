// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * One Talk route. Both streams are signed little-endian PCM16 mono, without a container. Cancel and join
 * capture before the first reply samples: only one direction may hold focus. Only a route opened as duplex
 * ([DuplexPcmSession]) captures and plays at the same time. Close cancels all pending work.
 */
interface LivePcm : AutoCloseable {
    suspend fun permission(): MicAnswer

    /** Cold. Collect to open the 16 kHz microphone, cancel collection to stop it. */
    fun capture(): Flow<ByteArray>

    /** One 24 kHz reply. Cancellation discards queued audio instead of draining it. */
    suspend fun play(pcm24: Flow<ByteArray>)

    /** The conversation broke off: said with [TalkSound.FAILURE], which outlasts [close]. */
    fun failed() = Unit

    /**
     * Completes after [close], once capture and playback have both let go of their devices, focus and route. Join it before
     * another microphone opens. Null for a route that captures or plays, never both: joining the collector is enough there.
     */
    val released: Job? get() = null

    override fun close()
}

internal interface LiveOutput {
    fun start()
    suspend fun write(bytes: ByteArray)
    suspend fun drain()
    fun release(drained: Boolean)
}

internal class CarOutput(private val sink: PcmSink) : LiveOutput {
    override fun start() = sink.begin(LIVE_REPLY)

    override suspend fun write(bytes: ByteArray) = sink.write(bytes)

    override suspend fun drain() = sink.drain()

    override fun release(drained: Boolean) {
        if (!drained) sink.abort()
    }
}

internal suspend fun askPermission(granted: () -> Boolean, requester: () -> MicPermissionRequester?): MicAnswer {
    if (granted()) return MicAnswer.GRANTED
    val activity = requester() ?: return MicAnswer.NEEDS_PHONE
    // An Activity can answer after cancellation or more than once. It retains only this one answer.
    val answer = CompletableDeferred<MicAnswer>()
    try {
        currentCoroutineContext().ensureActive()
        activity.request { ok -> answer.complete(if (ok) MicAnswer.GRANTED else MicAnswer.DENIED) }
        return answer.await()
    } finally {
        answer.cancel()
    }
}

/** Platform failures reach the caller as [message] alone, without their cause. */
internal suspend fun <T> sanitized(message: String, block: suspend () -> T): T = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    currentCoroutineContext().ensureActive()
    throw IOException(message)
}

/** No shared audio job: losing focus or cancelling one turn must not cancel the caller or a later turn. */
internal class LivePcmSession(
    private val granted: () -> Boolean,
    private val requester: () -> MicPermissionRequester?,
    private val focus: AudioFocus,
    private val car: CarAudioSeam?,
    private val phoneCapture: () -> Flow<ByteArray>,
    private val phoneOutput: () -> LiveOutput,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val muted: () -> Boolean = { false },
    private val sounds: TalkSounds = TalkSounds.NONE,
) : LivePcm {
    private val operations = mutableSetOf<Job>()
    private var closed = false

    @Volatile
    private var broken = false

    /** Another app has the audio, usually a call: no sound of ours goes into it. */
    @Volatile
    private var lost = false
    private val focused = AtomicBoolean()

    override suspend fun permission(): MicAnswer = sanitized("Live microphone permission unavailable") {
        operation {
            withContext(main) { askPermission(granted, requester) }
        }
    }

    override fun capture(): Flow<ByteArray> = flow {
        operation {
            check(granted() && !muted())
            val format = car?.microphoneFormat ?: LIVE_MIC
            val convert = LiveFrames(format, LIVE_MIC.sampleRate)
            takeFocus(FocusPurpose.CAPTURE)
            broken = false
            // Heard to its end first: the end pointer would take it for speech.
            sounds.play(TalkSound.OPEN)?.join()
            coroutineScope {
                // Even a stalled car or a backpressured collector must not leave a revoked microphone open.
                val privacy = launch {
                    while (true) {
                        delay(200)
                        check(granted() && !muted())
                    }
                }
                try {
                    var heard = false
                    val source = if (car != null) car.microphone() else phoneCapture()
                    source.collect { chunk ->
                        convert.accept(chunk) { frame ->
                            check(granted())
                            heard = true
                            emit(frame)
                        }
                    }
                    convert.finish()
                    check(heard) // A disconnected car can close the flow without ever opening its microphone.
                } catch (e: Exception) {
                    if (e !is CancellationException) broken = true
                    throw e
                } finally {
                    privacy.cancel()
                    if (!broken && !lost) sounds.play(TalkSound.CLOSE)
                }
            }
        }
    }.buffer(0).flowOn(io).catch { failure ->
        // Sanitize after the dispatcher boundary, including any platform cause or recovered stack trace.
        if (failure is CancellationException || failure !is Exception) throw failure
        throw IOException("Live microphone unavailable")
    }

    override suspend fun play(pcm24: Flow<ByteArray>) {
        sanitized("Live playback failed") {
            withContext(io) {
                operation {
                    val frames = LiveFrames(LIVE_REPLY, LIVE_REPLY.sampleRate)
                    var output: LiveOutput? = null
                    var drained = false
                    try {
                        pcm24.collect { chunk ->
                            frames.accept(chunk) { bytes ->
                                val device = output ?: run {
                                    // Wait for actual samples before taking focus from other audio.
                                    takeFocus(FocusPurpose.SPEECH)
                                    val opened = if (car != null) CarOutput(car.replies) else phoneOutput()
                                    output = opened // release even if start fails partway through
                                    sounds.quiet()
                                    opened.start()
                                    opened
                                }
                                job.ensureActive()
                                device.write(bytes)
                            }
                        }
                        frames.finish()
                        job.ensureActive()
                        output?.drain()
                        job.ensureActive()
                        drained = true
                    } finally {
                        output?.release(drained)
                    }
                }
            }
        }
    }

    private class FocusLost : CancellationException("Live audio focus lost")

    private inner class Turn(val job: Job) {
        var ownsFocus = false

        fun takeFocus(purpose: FocusPurpose) {
            job.ensureActive()
            check(focused.compareAndSet(false, true))
            ownsFocus = true
            // Bind the callback to this child, never a mutable 'current job'. Also handles synchronous loss.
            lost = false
            val granted = focus.request(purpose) {
                lost = true
                job.cancel(FocusLost())
            }
            if (!granted) lost = true
            check(granted)
            job.ensureActive()
        }
    }

    private suspend fun <T> operation(block: suspend Turn.() -> T): T = try {
        coroutineScope {
            val turn = Turn(coroutineContext.job)
            synchronized(operations) {
                if (closed) throw CancellationException("Live audio closed")
                operations.add(turn.job)
            }
            try {
                turn.job.ensureActive()
                turn.block()
            } finally {
                synchronized(operations) { operations.remove(turn.job) }
                if (turn.ownsFocus) {
                    try {
                        focus.abandon()
                    } finally {
                        focused.set(false)
                    }
                }
            }
        }
    } catch (e: FocusLost) {
        throw IOException("Live audio focus lost")
    }

    override fun failed() {
        broken = true
        if (!lost) sounds.play(TalkSound.FAILURE)
    }

    override fun close() {
        val active = synchronized(operations) {
            closed = true
            operations.toList()
        }
        active.forEach { it.cancel() }
    }
}
