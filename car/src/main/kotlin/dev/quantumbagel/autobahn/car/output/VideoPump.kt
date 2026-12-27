// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import dev.quantumbagel.autobahn.car.CarScrollTiming
import dev.quantumbagel.autobahn.car.ScrollCapture
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.geometry.Size
import dev.quantumbagel.autobahn.link.session.VideoResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** One output buffer, copied out of the codec. */
internal class EncodedOutput(
    val bytes: ByteArray,
    val isConfig: Boolean,
    val isKeyframe: Boolean,
    val ptsMicros: Long,
    val endOfStream: Boolean = false,
)

/** The running encoder as [VideoPump] reads it: `MediaCodec` in production ([CarEncoder]), a fake in tests. */
internal interface EncoderFeed {
    val name: String

    /** The configured frame rate, for pacing. */
    val fps: Int

    /** Waits briefly for the next output; null when none came in that time. Throws when the codec has failed. */
    suspend fun next(): EncodedOutput?
}

/** The encoder ran and then failed, and a new one did not help (or failed as well). */
class EncoderStopped(val encoder: String, val detail: String, cause: Throwable? = null) :
    OutputFailure("$encoder stopped: $detail") {
    init {
        cause?.let(::initCause)
    }
}

/**
 * Moves the encoder's output to the car: checks the codec configuration, paces and offers each unit, and never leaves a
 * frozen picture on a running session. An encoder that throws, ends its stream by itself or goes quiet while the screen
 * keeps drawing is replaced **once** ([run]); the new one starts with its configuration and a keyframe. When the new one
 * cannot be made, or fails before it has run for [SETTLED_MILLIS], the failure is thrown as [EncoderStopped]. One that
 * has run that long has recovered, so a later failure is a new one and gets its own replacement.
 *
 * [replaceEncoder] takes the same way for another reason: the picture is to be made differently from now on. That is no
 * failure and does not count as one.
 *
 * Pure Kotlin; one coroutine runs it. [requestConfig] and [stats] may be called from others.
 */
internal class VideoPump(
    private val frame: Size,
    private val sink: VideoSink,
    private val clock: MonotonicClock,
    private val paceVideo: Boolean = true,
    private val observer: VideoObserver? = null,
    /** How often the car's UI has drawn, or null while its picture is not expected to move (car's own screen, paused). */
    private val draws: () -> Long? = { null },
    private val onFirstOutput: suspend () -> Unit = {},
    /** An encoder's configuration passed [StreamCheck]. */
    private val onVerified: () -> Unit = {},
) {
    private val resendConfig = AtomicBoolean(false)
    private val replace = AtomicBoolean(false)

    @Volatile
    private var storedConfig: ByteArray? = null

    /** When the last keyframe was sent, on [clock]; 0 before the first. */
    @Volatile
    var lastKeyframeAt: Long = 0L
        private set

    /** Encoders replaced after a failure. */
    @Volatile
    var rebuilds: Int = 0
        private set

    private var index = 0L
    private var first = true

    private val encoded = AtomicLong()
    private val sent = AtomicLong()
    private val noFocus = AtomicLong()
    private val awaitingKey = AtomicLong()
    private val notReady = AtomicLong()
    private val configs = AtomicLong()
    private val keys = AtomicLong()
    private val bytes = AtomicLong()

    fun stats(): VideoStats = VideoStats(
        encoded = encoded.get(), sent = sent.get(), droppedNoFocus = noFocus.get(),
        droppedAwaitingKeyframe = awaitingKey.get(), droppedNotReady = notReady.get(), configsSent = configs.get(),
        keyframesSent = keys.get(), bytesSent = bytes.get(), encoderRebuilds = rebuilds,
    )

    /** The next keyframe is sent with the codec configuration before it. */
    fun requestConfig() = resendConfig.set(true)

    /** The running encoder is replaced as soon as the pump gets to it, because another configuration is wanted. */
    fun replaceEncoder() = replace.set(true)

    /**
     * Sends what [encoder] makes until the session ends or this is cancelled. [rebuild] releases the running encoder and
     * returns a new one; it gets the failure, or null when [replaceEncoder] asked for it. Throws an [OutputFailure] when
     * the picture cannot go on.
     */
    suspend fun run(encoder: EncoderFeed, rebuild: suspend (EncoderStopped?) -> EncoderFeed) {
        var feed = encoder
        var rebuiltAt: Long? = null
        while (true) {
            val failure = try {
                if (drain(feed) == Drained.SESSION_ENDED) return
                null
            } catch (e: EncoderStopped) {
                e
            }
            val since = rebuiltAt
            if (failure != null && since != null && clock.nowMillis() - since < SETTLED_MILLIS) throw failure
            feed = try {
                rebuild(failure)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val before = failure?.detail ?: "replaced for another configuration"
                throw EncoderStopped(
                    failure?.encoder ?: feed.name, "$before; a new encoder failed: ${e.javaClass.simpleName}: ${e.message}", e,
                )
            }
            if (failure == null) continue
            rebuilds++
            rebuiltAt = clock.nowMillis()
        }
    }

    private enum class Drained { SESSION_ENDED, REPLACE }

    private suspend fun next(feed: EncoderFeed): EncodedOutput? = try {
        feed.next()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A teardown that did not wait for this pump releases the codec under it: that is an end, not a failure.
        currentCoroutineContext().ensureActive()
        throw EncoderStopped(feed.name, "${e.javaClass.simpleName}: ${e.message}", e)
    }

    private suspend fun drain(feed: EncoderFeed): Drained {
        val pacer = if (paceVideo) FramePacer(feed.fps) else null
        var pendingConfig: ByteArray? = null
        var verified = false
        var keyframeSeen = false
        var quietSince: Long? = null
        var drawsWhenQuiet = 0L
        while (true) {
            currentCoroutineContext().ensureActive()
            if (replace.getAndSet(false)) return Drained.REPLACE
            val out = next(feed)
            if (out == null) {
                val drawn = draws()
                val now = clock.nowMillis()
                val since = quietSince
                when {
                    drawn == null -> quietSince = null
                    since == null -> {
                        quietSince = now
                        drawsWhenQuiet = drawn
                    }

                    now - since >= STALL_MILLIS && drawn - drawsWhenQuiet >= STALL_DRAWS ->
                        throw EncoderStopped(feed.name, "no output for ${now - since} ms while the screen kept drawing")
                }
                continue
            }
            quietSince = null
            // Nothing here ever ends the stream, so a codec that says it ended has given up.
            if (out.endOfStream) throw EncoderStopped(feed.name, "the encoder ended its stream")
            if (out.bytes.isEmpty()) continue
            val timing = if (out.isConfig) null else CarScrollTiming.active
            timing?.picture(out.ptsMicros)
            encoded.incrementAndGet()
            if (first) {
                first = false
                onFirstOutput()
            }
            if (out.isConfig) {
                val config = (pendingConfig ?: ByteArray(0)) + out.bytes
                if (!StreamCheck.hasBoth(config) && pendingConfig == null) {
                    pendingConfig = config // SPS and PPS in two buffers: wait for the second
                    continue
                }
                pendingConfig = null
                if (!verified) {
                    // Before anything reaches the car: Baseline, the car's frame size, SPS and PPS.
                    StreamCheck.verify(config, frame)?.let { throw StreamRejected(feed.name, it) }
                    verified = true
                    onVerified()
                }
                storedConfig = config
                resendConfig.set(false)
                offer(config, true, false, out.ptsMicros)
                continue
            }
            if (!verified) {
                throw StreamRejected(
                    feed.name,
                    StreamProblem(StreamProblem.Kind.NO_SPS, "a picture came before a complete codec configuration"),
                )
            }
            if (out.isKeyframe) {
                keyframeSeen = true
            } else if (!keyframeSeen) {
                // The car may still hold the previous encoder's pictures; a delta against those is garbage.
                awaitingKey.incrementAndGet()
                continue
            }
            if (out.isKeyframe && resendConfig.getAndSet(false)) {
                pacer?.reset()
                storedConfig?.let { offer(it, true, false, out.ptsMicros) }
            }
            // Neither a codec buffer nor the link's writer lock is held while waiting. The session
            // still checks focus, reference-frame validity and its ACK window after the wait.
            val waitMs = (pacer?.waitMicros(out.ptsMicros, System.nanoTime() / 1_000) ?: 0L) / 1_000
            if (waitMs > 0) {
                val sleepNs = timing?.nowNs() ?: 0L
                delay(waitMs)
                timing?.slept(sleepNs)
            }
            when (offer(out.bytes, false, out.isKeyframe, out.ptsMicros, timing)) {
                VideoResult.Sent -> pacer?.sent(System.nanoTime() / 1_000)
                is VideoResult.Dropped -> pacer?.reset()
                VideoResult.SessionEnded -> return Drained.SESSION_ENDED
            }
        }
    }

    private suspend fun offer(
        data: ByteArray, isConfig: Boolean, isKey: Boolean, pts: Long, timing: ScrollCapture? = null,
    ): VideoResult {
        val at = index++
        val startNs = timing?.nowNs() ?: 0L
        val r = sink.offer(data, isConfig, isKey, pts)
        timing?.offered(startNs, r)
        when (r) {
            VideoResult.Sent -> {
                sent.incrementAndGet()
                bytes.addAndGet(data.size.toLong())
                if (isConfig) configs.incrementAndGet()
                if (isKey) {
                    keys.incrementAndGet()
                    lastKeyframeAt = clock.nowMillis()
                }
            }

            is VideoResult.Dropped -> when (r.reason) {
                VideoResult.DropReason.NO_FOCUS -> noFocus.incrementAndGet()
                VideoResult.DropReason.AWAITING_KEYFRAME -> awaitingKey.incrementAndGet()
                VideoResult.DropReason.NOT_READY -> notReady.incrementAndGet()
            }

            VideoResult.SessionEnded -> Unit
        }
        observer?.onUnit(EncodedUnit(data.copyOf(), isConfig, isKey, pts, at), r)
        return r
    }

    companion object {
        /**
         * An encoder this quiet while the screen drew at least [STALL_DRAWS] times has stopped without saying so. The
         * idle redraw draws about once a second, so a still screen reaches both.
         */
        const val STALL_MILLIS: Long = 5_000
        const val STALL_DRAWS: Long = 3

        /** How long a replacement must run before its own failure counts as a new one. */
        const val SETTLED_MILLIS: Long = 30_000
    }
}
