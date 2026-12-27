// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.assistant.android.audio

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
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
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference

/** A microphone and a speaker that can be open together because the one does not hear the other. */
internal interface DuplexRoute {
    /** Asks for the route. It can take a moment until it is [intact]. */
    fun enter()

    /** Undoes [enter], also one that threw. */
    fun leave()

    /** The route is still the one asked for. Callable from any thread. */
    fun intact(): Boolean

    /**
     * Cold, in [LIVE_MIC]'s format. [echoFree] runs before the first samples, once echo cancellation is known to be on.
     * Fails when it cannot be turned on, or as soon as it is off.
     */
    fun capture(echoFree: () -> Unit): Flow<ByteArray>

    fun output(): LiveOutput
}

/**
 * [LivePcm] whose microphone stays open while replies play. Cancelling [play] flushes that reply and leaves the microphone
 * alone, and the other way around. The two share one audio focus and one [route], taken by the first and given back by the
 * last.
 *
 * Whatever makes listening while speaking unsafe ends both, and this session for good: echo cancellation that is not on,
 * another route, a revoked, muted or failed microphone, or lost focus. It never goes on with one of them or with another
 * microphone; the caller may offer turn-taking.
 */
internal class DuplexPcmSession(
    private val granted: () -> Boolean,
    private val requester: () -> MicPermissionRequester?,
    private val focus: AudioFocus,
    private val route: DuplexRoute,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val main: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val muted: () -> Boolean = { false },
    private val sounds: TalkSounds = TalkSounds.NONE,
) : LivePcm {
    /** Each until its teardown is over. Also the lock for [closed] and [ended]. Never held during a platform call. */
    private val operations = mutableSetOf<Job>()
    private val teardown = Job()
    override val released: Job get() = teardown

    @Volatile
    private var closed = false

    @Volatile
    private var ended = false

    @Volatile
    private var broken = false

    /** Another app has the audio, usually a call: no sound of ours goes into it. */
    @Volatile
    private var lost = false

    /** The lock for [holders] and [entered], held while focus and route are taken or given back. */
    private val sharing = Any()
    private var holders = 0
    private var entered = false

    /** Whose loss of focus counts. An earlier request can still be told of one after it was given back. */
    @Volatile
    private var owner: Any? = null

    /** The one microphone. Completes when its echo is cancelled or it is closed again. */
    private val microphone = AtomicReference<CompletableDeferred<Unit>?>()

    /** The one reply that has the speaker. */
    private val speaking = AtomicReference<Job?>()

    override suspend fun permission(): MicAnswer = sanitized("Live microphone permission unavailable") {
        operation {
            withContext(main) { askPermission(granted, requester) }
        }
    }

    override fun capture(): Flow<ByteArray> = flow {
        operation {
            check(granted() && !muted())
            val opening = CompletableDeferred<Unit>()
            check(microphone.compareAndSet(null, opening))
            try {
                broken = false
                hold { granted() && !muted() }
                // Not into a reply. One that starts now waits for the microphone, so it cannot meet the sound either.
                if (speaking.get() == null) sounds.play(TalkSound.OPEN)?.join() else sounds.quiet()
                val convert = LiveFrames(LIVE_MIC, LIVE_MIC.sampleRate)
                route.capture { opening.complete(Unit) }.collect { chunk ->
                    check(opening.isCompleted)
                    convert.accept(chunk) { frame ->
                        check(granted())
                        emit(frame)
                    }
                }
                error("The microphone ended")
            } catch (e: Exception) {
                // Before a reply that waits for this microphone goes on.
                if (e !is CancellationException) end()
                throw e
            } finally {
                microphone.set(null)
                opening.complete(Unit)
                if (!broken && !ended && !lost) sounds.play(TalkSound.CLOSE, speaking.get())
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
                                if (output == null) {
                                    // Wait for actual samples before taking focus from other audio.
                                    check(speaking.compareAndSet(null, job))
                                    hold { true }
                                }
                                awaitEchoFree()
                                val device = output ?: route.output().also {
                                    output = it // release even if start fails partway through
                                    sounds.quiet()
                                    job.ensureActive()
                                    it.start()
                                    // A microphone can have begun to open meanwhile.
                                    awaitEchoFree()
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
                        try {
                            output?.release(drained)
                        } finally {
                            speaking.compareAndSet(job, null)
                        }
                    }
                }
            }
        }
    }

    /** Nothing is played while a microphone opens: whether it would hear the reply is not known yet. */
    private suspend fun awaitEchoFree() {
        while (true) {
            val opening = microphone.get() ?: return
            if (opening.isCompleted) return
            opening.await()
        }
    }

    private class Ended : CancellationException("Live audio ended")

    /** Ends listening and speaking. Callable from any thread. */
    private fun end() {
        broken = true
        val active = synchronized(operations) {
            ended = true
            operations.toList()
        }
        active.forEach { it.cancel(Ended()) }
    }

    private inner class Operation(private val scope: CoroutineScope) {
        val job = scope.coroutineContext.job
        private var holds = false
        private var watch: Job? = null

        /** Takes a share of focus and route, and ends the session when the route or [allowed] no longer holds. */
        suspend fun hold(allowed: () -> Boolean) {
            job.ensureActive()
            try {
                synchronized(sharing) {
                    holds = true
                    // Not bound to this operation: another one can share it while this one is being cancelled.
                    if (holders++ == 0) take()
                    check(entered)
                }
                job.ensureActive()
                val settled = withTimeoutOrNull(SETTLE_MS) {
                    while (!route.intact()) delay(20)
                    true
                }
                check(settled == true)
            } catch (e: Exception) {
                if (e !is CancellationException) end()
                throw e
            }
            // Even a stalled device or a backpressured collector must not leave a revoked microphone open.
            watch = scope.launch {
                while (true) {
                    delay(WATCH_MS)
                    val intact = try {
                        allowed() && route.intact()
                    } catch (_: Exception) {
                        false
                    }
                    if (!intact) end()
                }
            }
        }

        fun release() {
            watch?.cancel()
            if (!holds) return
            synchronized(sharing) {
                if (--holders > 0) return
                owner = null
                try {
                    if (entered) route.leave()
                } finally {
                    entered = false
                    focus.abandon()
                }
            }
        }
    }

    private fun take() {
        val mine = Any()
        owner = mine
        val granted = focus.request(FocusPurpose.CAPTURE) {
            if (owner === mine) {
                lost = true
                end()
            }
        }
        if (!granted) lost = true
        // The loss can come before the request returns.
        check(granted && !ended && !closed)
        try {
            route.enter()
        } catch (e: Exception) {
            route.leave()
            throw e
        }
        entered = true
    }

    private suspend fun <T> operation(block: suspend Operation.() -> T): T = try {
        coroutineScope {
            val operation = Operation(this)
            synchronized(operations) {
                if (closed) throw CancellationException("Live audio closed")
                if (ended) throw Ended()
                operations.add(operation.job)
            }
            try {
                operation.job.ensureActive()
                operation.block()
            } finally {
                try {
                    operation.release()
                } finally {
                    val last = synchronized(operations) {
                        operations.remove(operation.job)
                        closed && operations.isEmpty()
                    }
                    if (last) teardown.complete()
                }
            }
        }
    } catch (e: Ended) {
        throw IOException("Live audio ended")
    }

    override fun failed() {
        broken = true
        // After a reply that is being stopped; not at all while one goes on.
        if (!lost) sounds.play(TalkSound.FAILURE, speaking.get())
    }

    override fun close() {
        val active = synchronized(operations) {
            closed = true
            operations.toList()
        }
        if (active.isEmpty()) teardown.complete()
        active.forEach { it.cancel() }
    }

    private companion object {
        /** Longest until the platform reports the route that was asked for. */
        const val SETTLE_MS = 1_500L
        const val WATCH_MS = 200L
    }
}
