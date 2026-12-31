// SPDX-License-Identifier: GPL-3.0-or-later
package dev.quantumbagel.autobahn.car.output

import android.content.Context
import android.media.MediaCodec
import androidx.compose.runtime.Composable
import dev.quantumbagel.autobahn.link.MonotonicClock
import dev.quantumbagel.autobahn.link.session.VideoFormat
import dev.quantumbagel.autobahn.link.session.VideoResult
import dev.quantumbagel.autobahn.link.timeline.LinkTimeline
import dev.quantumbagel.autobahn.link.timeline.Mark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How the renderer (display + presentation) and the encoder start relative to each other. */
enum class StartupMode {
    /** Encoder first, then the display on its surface, then the presentation. */
    SERIAL,

    /** Display (without a surface) and presentation on the main thread while the encoder starts on another; then join. */
    CONCURRENT,
}

/** Startup steps, reported to [CarOutputOptions.stepObserver] (tests pause and detach at each one). */
enum class OutputStep { ENCODER_STARTING, ENCODER_READY, DISPLAY_CREATED, PRESENTATION_SHOWN, SURFACE_ATTACHED, FIRST_FRAME }

/** One encoder output buffer as it was offered to the session. */
class EncodedUnit(
    val bytes: ByteArray,
    val isConfig: Boolean,
    val isKeyframe: Boolean,
    val ptsMicros: Long,
    val index: Long
)

fun interface VideoObserver {
    /** Called on the pump thread with a copy of each unit and what the session did with it. */
    fun onUnit(unit: EncodedUnit, result: VideoResult)
}

/** Where encoded units go: `CarSession.offerVideo` in production. */
fun interface VideoSink {
    suspend fun offer(accessUnit: ByteArray, isConfig: Boolean, isKeyframe: Boolean, timestampMicros: Long): VideoResult
}

data class CarOutputOptions(
    /**
     * Serial by default: on the emulator (simulated receiver, 10 + 10 sessions each) concurrent startup showed no
     * consistent gain, and serial never shows a display without a surface. Re-measure on phones before changing it.
     */
    val startupMode: StartupMode = StartupMode.SERIAL,
    /** 60 fps is used only if the head unit offers it, this is true, and the encoder says it can. */
    val allowSixtyFps: Boolean = true,
    val keyframeSeconds: Float = 2f,
    val tailRedrawMillis: Long = 120,
    /** 0 disables the idle redraw. */
    val idleRedrawMillis: Long = 1_000,
    /** Diagnostics and tests: called (and awaited) at each startup step. */
    val stepObserver: (suspend (OutputStep) -> Unit)? = null,
    val videoObserver: VideoObserver? = null,
    /** Disable for a same-device control run of FramePacingTest. No effect on the negotiated rate. */
    val paceVideo: Boolean = true,
)

/**
 * Milliseconds of the session's monotonic clock; null = not reached. [encoder] is the configuration that started
 * (codec name, hardware or software, size, rate, bitrate, profile, level); [encoderName] the codec's name alone.
 */
data class OutputMarks(
    val mode: StartupMode,
    val videoReadyAt: Long,
    val encoderReadyAt: Long? = null,
    val rendererShownAt: Long? = null,
    val outputReadyAt: Long? = null,
    val firstEncodedAt: Long? = null,
    val encoder: String? = null,
    val encoderRefusals: Int = 0,
    val encoderName: String? = null,
    val encoderHardware: Boolean? = null,
    /** Configured rate after codec fallback, not a measurement of delivered frames. */
    val encoderFps: Int? = null,
    /** What the encoder is asked for now and the least it was asked for, bits a second. */
    val bitrate: Int? = null,
    val lowestBitrate: Int? = null,
    /** The emitted codec configuration passed [StreamCheck] (Baseline, the car's frame size, SPS and PPS). */
    val streamVerified: Boolean = false,
)

/** Why this phone could not make the car's picture, typed; [encoder] is the codec involved, if one was chosen. */
data class OutputProblem(val kind: Kind, val encoder: String?, val detail: String) {
    enum class Kind {
        /** No encoder offers H.264 Baseline, or every Baseline configuration was refused. */
        NO_BASELINE_ENCODER,

        /** The encoder produced another profile than Baseline. */
        STREAM_NOT_BASELINE,

        /** The encoder's frame is not the size the car asked for. */
        STREAM_WRONG_SIZE,

        /** The codec configuration lacked an SPS or PPS, or could not be read. */
        STREAM_INCOMPLETE,

        /** The encoder, the display or the presentation failed to start. */
        START_FAILED,

        /** The encoder ran, then failed, and starting it again did not help ([EncoderStopped]). */
        ENCODER_STOPPED,

        /** The app's screen on the car display failed and drawing it again did not help ([ScreenFailed]). */
        SCREEN_FAILED,
    }

    companion object {
        fun of(t: Throwable, encoder: String?): OutputProblem = when (t) {
            is CarEncoder.NoEncoderException -> OutputProblem(Kind.NO_BASELINE_ENCODER, null, t.message.orEmpty())
            is StreamRejected -> OutputProblem(
                when (t.problem.kind) {
                    StreamProblem.Kind.NOT_BASELINE -> Kind.STREAM_NOT_BASELINE
                    StreamProblem.Kind.WRONG_SIZE -> Kind.STREAM_WRONG_SIZE
                    else -> Kind.STREAM_INCOMPLETE
                },
                t.encoder, t.problem.detail,
            )

            is EncoderStopped -> OutputProblem(Kind.ENCODER_STOPPED, t.encoder, t.detail)
            is ScreenFailed -> OutputProblem(Kind.SCREEN_FAILED, null, t.message.orEmpty())
            else -> OutputProblem(Kind.START_FAILED, encoder, "${t.javaClass.simpleName}: ${t.message.orEmpty()}")
        }
    }
}

data class VideoStats(
    val encoded: Long = 0,
    val sent: Long = 0,
    val droppedNoFocus: Long = 0,
    val droppedAwaitingKeyframe: Long = 0,
    val droppedNotReady: Long = 0,
    val configsSent: Long = 0,
    val keyframesSent: Long = 0,
    val bytesSent: Long = 0,
    val uiDraws: Long = 0,
    val redrawPulses: Long = 0,
    val displayPaused: Boolean = false,
    val displayPauses: Int = 0,
    /** Encoders replaced after they failed mid-session. */
    val encoderRebuilds: Int = 0,
)

/**
 * The car picture for one session: [CarScreen] (our UI on our own display) feeding a [CarEncoder], whose output goes to
 * [sink] honouring its backpressure. Startup runs per [CarOutputOptions.startupMode]. Teardown is split into steps so
 * the session owner can run them in its defined order: [cancelStartup], [stopPump], [dismissPresentation],
 * [releaseDisplay], [releaseEncoder].
 */
class CarOutput(
    private val context: Context,
    val format: VideoFormat,
    content: @Composable () -> Unit,
    onBackUnhandled: () -> Unit,
    private val options: CarOutputOptions,
    private val sink: VideoSink,
    private val timeline: LinkTimeline,
    private val clock: MonotonicClock,
) : OutputParts {
    @Volatile
    var encoder: CarEncoder? = null
        private set

    val screen = CarScreen(
        context, format, content, onBackUnhandled, options.tailRedrawMillis, options.idleRedrawMillis,
        framesPerSecond = { encoder?.attempt?.fps ?: START_FPS },
    )

    /** The phone is too warm for the full picture. */
    @Volatile
    private var slower = false
    private val bitrate = BitrateControl(clock::nowMillis)

    @Volatile
    var marks: OutputMarks = OutputMarks(options.startupMode, clock.nowMillis())
        private set

    private var startJob: Job? = null

    private var pumpJob: Job? = null
    private var keeperJob: Job? = null

    /** The car shows our picture; false while it shows its own screen (nothing is drawn into the encoder then). */
    @Volatile
    private var carShowing = true

    private val encoderLock = Any()
    private var encoderClosed = false

    private val pump = VideoPump(
        format.frame, sink, clock, options.paceVideo, options.videoObserver,
        draws = { if (carShowing && !screen.paused) screen.draws else null },
        onFirstOutput = {
            marks = marks.copy(firstEncodedAt = clock.nowMillis())
            step(OutputStep.FIRST_FRAME)
        },
        onVerified = { marks = marks.copy(streamVerified = true) },
    )

    fun stats(): VideoStats = pump.stats().copy(
        uiDraws = screen.draws, redrawPulses = screen.pulses,
        displayPaused = screen.paused, displayPauses = screen.pauseCount,
    )

    private suspend fun step(s: OutputStep) {
        options.stepObserver?.invoke(s)
    }

    /**
     * Starts the output in [scope]; [onFailure] gets a failure that ends the picture, at startup or later (not
     * cancellation); [onReady] is called once the presentation is shown, the encoder runs and the pump has started (not
     * when startup was cancelled or failed).
     */
    fun launch(scope: CoroutineScope, onFailure: (Throwable) -> Unit, onReady: () -> Unit = {}): Job {
        screen.onFailed = onFailure
        val job = scope.launch {
            try {
                start(scope, onFailure)
                onReady()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                onFailure(e)
            }
        }
        startJob = job
        return job
    }

    private suspend fun start(scope: CoroutineScope, onFailure: (Throwable) -> Unit) {
        val candidates = withContext(Dispatchers.IO) { EncoderProbe.candidates(format.frame) }
        fun attempts(): List<EncoderAttempt> {
            val request =
                EncoderRequest(format.frame, format.framesPerSecond, options.allowSixtyFps, options.keyframeSeconds)
            val usual = EncoderPlanner.attempts(request, candidates)
            // A slower picture that no encoder makes is better made as before than not at all.
            return if (slower) EncoderPlanner.attempts(request.copy(slower = true), candidates) + usual else usual
        }
        runOutputStartup(options.startupMode, Platform(attempts()), ::step)
        marks = marks.copy(outputReadyAt = clock.nowMillis())
        val e = checkNotNull(encoder)
        // The car took its screen back while the output was starting: do not encode for nobody.
        withContext(Dispatchers.Main) { if (!carShowing) screen.detachSurface() }
        pumpJob = scope.launch(Dispatchers.IO) {
            CarResources.videoPumps.incrementAndGet()
            try {
                pump.run(CodecFeed(e)) { failure -> CodecFeed(rebuildEncoder(attempts(), failure)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                onFailure(e)
            } finally {
                CarResources.videoPumps.decrementAndGet()
            }
        }
        keeperJob = scope.launch { keepKeyframes() }
    }

    /** Creates an encoder this output owns. One that comes up after [releaseEncoder] is released at once. */
    private fun openEncoder(attempts: List<EncoderAttempt>): CarEncoder {
        val e = CarEncoder.create(attempts)
        synchronized(encoderLock) {
            if (!encoderClosed) {
                encoder = e
                return e
            }
        }
        e.release()
        throw kotlinx.coroutines.CancellationException("the output was released")
    }

    /**
     * The encoder failed, or is to be another ([failure] null): take the display off it, release it, start a new one and
     * draw into that. The first units a new encoder makes are its codec configuration and a keyframe, so the car's decoder
     * starts over cleanly. Called on the pump's own coroutine: nothing dequeues meanwhile.
     */
    private suspend fun rebuildEncoder(attempts: List<EncoderAttempt>, failure: EncoderStopped?): CarEncoder {
        android.util.Log.w("autobahn-car", "a new video encoder: ${failure?.detail ?: if (slower) "slower" else "full speed"}")
        withContext(Dispatchers.Main) { screen.detachSurface() }
        val old = synchronized(encoderLock) { encoder.also { encoder = null } }
        old?.release()
        val e = openEncoder(attempts)
        describe(e)
        applyBitrate()
        pump.requestConfig()
        // The focus may have changed meanwhile; setCarShowing had no encoder to attach then.
        withContext(Dispatchers.Main) { if (carShowing) screen.attachSurface(e.surface) }
        return e
    }

    /**
     * Makes the picture at 30 frames a second and a lower bitrate from now on, or at full speed again. An encoder that
     * already runs at that rate only gets the other bitrate. Before the output has started it starts that way.
     */
    fun setSlower(slower: Boolean) {
        if (this.slower == slower) return
        this.slower = slower
        val e = encoder ?: return
        if (wantedFps() == e.attempt.fps) applyBitrate() else pump.replaceEncoder()
    }

    private fun wantedFps() = EncoderPlanner.wantedFps(
        EncoderRequest(format.frame, format.framesPerSecond, options.allowSixtyFps, slower = slower),
    )

    /** How long the car took to confirm pictures since the last call, about once a second (`CarSession.takeVideoAckDelay`). */
    fun onAckDelay(worstMillis: Long?) {
        if (bitrate.update(worstMillis)) applyBitrate()
    }

    private fun applyBitrate() {
        val e = encoder ?: return
        val planned = EncoderPlanner.bitrateFor(format.frame, e.attempt.fps) * if (slower) EncoderPlanner.SLOWER_SHARE else 1.0
        val wanted = minOf(planned, e.attempt.maxBitrate.toDouble()) * bitrate.share
        e.changeBitrate(wanted.toInt().coerceAtLeast(minOf(EncoderPlanner.MIN_BITRATE, e.attempt.bitrate)))
        marks = marks.copy(bitrate = e.bitrate, lowestBitrate = minOf(marks.lowestBitrate ?: e.bitrate, e.bitrate))
    }

    private fun describe(e: CarEncoder) {
        marks = marks.copy(
            encoder = e.attempt.toString(),
            encoderRefusals = e.refused.size,
            encoderName = e.attempt.codecName,
            encoderHardware = e.attempt.hardware,
            encoderFps = e.attempt.fps,
            bitrate = e.bitrate,
            lowestBitrate = minOf(marks.lowestBitrate ?: e.bitrate, e.bitrate),
        )
    }

    /**
     * Encoders count the keyframe interval in frames, and a static screen produces about one frame a second, so on its
     * own a still picture would get a keyframe only every minute or so. This asks for one whenever none was sent for
     * [CarOutputOptions.keyframeSeconds], so a receiver that joins late can always decode within that time.
     */
    private suspend fun keepKeyframes() {
        val period = (options.keyframeSeconds * 1000).toLong().coerceAtLeast(500)
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        while (true) {
            delay(period / 4)
            if (carShowing && clock.nowMillis() - pump.lastKeyframeAt >= period) {
                encoder?.requestSyncFrame()
                // Draw a moment later, so the request is in place before the frame reaches the encoder.
                main.postDelayed({ screen.pulse() }, SYNC_PULSE_DELAY_MILLIS)
            }
        }
    }

    /** The steps of startup over the real encoder, virtual display and presentation (sequenced by [runOutputStartup]). */
    private inner class Platform(private val attempts: List<EncoderAttempt>) : OutputPlatform {
        override suspend fun createEncoder() {
            val e = withContext(Dispatchers.IO) { openEncoder(attempts) }
            timeline.mark(Mark.ENCODER_READY)
            marks = marks.copy(encoderReadyAt = clock.nowMillis())
            describe(e)
        }

        override suspend fun createDisplay(withEncoderSurface: Boolean) {
            val surface = if (withEncoderSurface) checkNotNull(encoder).surface else null
            withContext(Dispatchers.Main) { screen.createDisplay(surface) }
        }

        override suspend fun showPresentation() {
            withContext(Dispatchers.Main) { screen.show() }
            marks = marks.copy(rendererShownAt = clock.nowMillis())
        }

        override suspend fun attachSurface() {
            val surface = checkNotNull(encoder).surface
            withContext(Dispatchers.Main) { screen.attachSurface(surface) }
        }
    }

    /**
     * The car shows our picture again ([showing]) or its own screen. Unfocused, the display stops drawing into the
     * encoder and the redraws and keyframe requests stop, so nothing is encoded for nobody (the session would drop it
     * anyway). Focused again, the surface is attached; the session's keyframe request that follows the focus
     * ([requestKeyframe]) makes the next units sent the codec configuration and a sync frame. Main thread.
     */
    fun setCarShowing(showing: Boolean) {
        carShowing = showing
        // Whatever keyframe goes out first once the car shows us again carries the configuration before it.
        if (!showing) pump.requestConfig()
        screen.setFocused(showing)
        val e = encoder ?: return
        if (showing) screen.attachSurface(e.surface) else screen.detachSurface()
    }

    /** The car asked for a keyframe: resend the codec config before it, request a sync frame, and draw once. */
    fun requestKeyframe() {
        pump.requestConfig()
        encoder?.requestSyncFrame()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ screen.pulse() }, SYNC_PULSE_DELAY_MILLIS)
    }

    // ------------------------------------------------------------------------------------------------ teardown steps

    override suspend fun cancelStartup() {
        startJob?.cancelAndJoin()
    }

    /** Bounded: a pump stuck in a write the transport will not release is left to the transport's own close. */
    override suspend fun stopPump() {
        keeperJob?.cancel()
        val j = pumpJob ?: return
        j.cancel()
        withTimeoutOrNull(PUMP_JOIN_MILLIS) { j.join() }
    }

    override suspend fun dismissPresentation(): Unit =
        withContext(NonCancellable + Dispatchers.Main) { screen.dismiss() }

    override suspend fun releaseDisplay(): Unit =
        withContext(NonCancellable + Dispatchers.Main) { screen.releaseDisplay() }

    override suspend fun releaseEncoder(): Unit = withContext(NonCancellable + Dispatchers.IO) {
        val e = synchronized(encoderLock) {
            encoderClosed = true
            encoder.also { encoder = null }
        }
        e?.release()
    }

    private companion object {
        const val PUMP_JOIN_MILLIS = 2_000L
        const val SYNC_PULSE_DELAY_MILLIS = 40L

        /** Before there is an encoder. */
        const val START_FPS = 30
    }
}

/** `MediaCodec`'s output as [VideoPump] reads it. No codec buffer is held once [next] has returned. */
private class CodecFeed(private val enc: CarEncoder) : EncoderFeed {
    private val info = MediaCodec.BufferInfo()
    override val name: String get() = enc.attempt.codecName
    override val fps: Int get() = enc.attempt.fps

    override suspend fun next(): EncodedOutput? {
        val idx = enc.codec.dequeueOutputBuffer(info, DEQUEUE_MICROS)
        if (idx < 0) return null
        val data = try {
            val buf = enc.codec.getOutputBuffer(idx)
            val out = ByteArray(info.size)
            if (buf != null && info.size > 0) {
                buf.position(info.offset)
                buf.get(out, 0, info.size)
            }
            out
        } finally {
            runCatching { enc.codec.releaseOutputBuffer(idx, false) }
        }
        val isConfig = (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
        return EncodedOutput(
            data, isConfig,
            isKeyframe = !isConfig && (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0,
            ptsMicros = info.presentationTimeUs,
            endOfStream = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0,
        )
    }

    private companion object {
        /**
         * A picture is handed over the moment there is one; this is only how soon the end of a session or another encoder
         * is noticed while the screen stands still.
         */
        const val DEQUEUE_MICROS = 100_000L
    }
}
